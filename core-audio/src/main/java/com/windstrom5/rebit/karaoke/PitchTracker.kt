package com.windstrom5.rebit.karaoke

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Singing pitch, shared by the melody extractor (vocal stem) and the live mic.
 *
 * Audio is low-passed and decimated to about 11 kHz first: a voice's fundamental is
 * under 1.1 kHz, and YIN's cost grows with window x lag, so this keeps a whole song
 * at a few seconds of CPU on a phone. Then YIN (de Cheveigné & Kawahara 2002):
 * cumulative-mean-normalised difference, absolute threshold, parabolic refinement.
 *
 * Feed any amount of mono float PCM; [onFrame] fires once per hop with the pitch in Hz
 * (0 = unvoiced) and the frame's RMS.
 */
class PitchTracker(
    inputRate: Int,
    hopMs: Int = 10,
    private val onFrame: (hz: Float, rms: Float) -> Unit,
) {
    private val factor = (inputRate / TARGET_RATE).coerceAtLeast(1)
    val rate: Int = inputRate / factor
    private val window = if (rate >= 16_000) 1024 else 512
    private val hop = (rate * hopMs / 1000).coerceAtLeast(1)
    private val minTau = rate / MAX_HZ
    private val maxTau = minOf(rate / MIN_HZ, window / 2)

    private val lowpass = if (factor > 1) Lowpass(inputRate, rate * 0.4f) else null
    private var phase = 0
    private var acc = 0f

    private val ring = FloatArray(window)
    private val buf = FloatArray(window)
    private var head = 0
    private var filled = 0
    private var sinceHop = 0
    private val diff = FloatArray(maxTau + 1)

    fun feed(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
        for (i in offset until offset + length) {
            val x = lowpass?.process(samples[i]) ?: samples[i]
            if (factor > 1) {
                acc += x
                if (++phase < factor) continue
                push(acc / factor)
                acc = 0f
                phase = 0
            } else {
                push(x)
            }
        }
    }

    private fun push(x: Float) {
        ring[head] = x
        head = (head + 1) % window
        if (filled < window) filled++
        if (filled == window && ++sinceHop >= hop) {
            sinceHop = 0
            analyse()
        }
    }

    private fun analyse() {
        System.arraycopy(ring, head, buf, 0, window - head)
        System.arraycopy(ring, 0, buf, window - head, head)
        var sq = 0.0
        for (v in buf) sq += v * v
        val rms = sqrt(sq / window).toFloat()
        onFrame(if (rms < SILENCE) 0f else yin(), rms)
    }

    private fun yin(): Float {
        val w = window - maxTau
        diff[0] = 1f
        var running = 0f
        for (tau in 1..maxTau) {
            var s = 0f
            for (j in 0 until w) {
                val d = buf[j] - buf[j + tau]
                s += d * d
            }
            running += s
            diff[tau] = if (running > 0f) s * tau / running else 1f
        }
        var tau = minTau
        while (tau <= maxTau && diff[tau] >= THRESHOLD) tau++
        if (tau > maxTau) return 0f
        while (tau + 1 <= maxTau && diff[tau + 1] < diff[tau]) tau++
        val refined = if (tau in 1 until maxTau) {
            val a = diff[tau - 1]
            val b = diff[tau]
            val c = diff[tau + 1]
            val den = a + c - 2 * b
            if (den != 0f) tau + (a - c) / (2 * den) else tau.toFloat()
        } else {
            tau.toFloat()
        }
        return rate / refined
    }

    /** Two cascaded biquads: a 4th-order Butterworth low-pass ahead of decimation. */
    private class Lowpass(sampleRate: Int, cutoff: Float) {
        private val a = Biquad(sampleRate, cutoff, 0.5412f)
        private val b = Biquad(sampleRate, cutoff, 1.3066f)
        fun process(x: Float) = b.process(a.process(x))
    }

    private class Biquad(sampleRate: Int, cutoff: Float, q: Float) {
        private val b0: Float
        private val b1: Float
        private val b2: Float
        private val a1: Float
        private val a2: Float
        private var z1 = 0f
        private var z2 = 0f

        init {
            val w = 2 * Math.PI * cutoff / sampleRate
            val alpha = Math.sin(w) / (2 * q)
            val cos = Math.cos(w)
            val a0 = 1 + alpha
            b0 = ((1 - cos) / 2 / a0).toFloat()
            b1 = ((1 - cos) / a0).toFloat()
            b2 = b0
            a1 = (-2 * cos / a0).toFloat()
            a2 = ((1 - alpha) / a0).toFloat()
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    companion object {
        const val TARGET_RATE = 11_025
        const val MIN_HZ = 70
        const val MAX_HZ = 1100
        private const val THRESHOLD = 0.15f
        private const val SILENCE = 0.004f

        /** MIDI note number (fractional) for a frequency; A4 = 440 Hz = 69. */
        fun hzToMidi(hz: Float): Float = (69 + 12 * ln(hz / 440.0) / ln(2.0)).toFloat()

        private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

        fun midiName(midi: Float): String {
            val n = Math.round(midi)
            return NAMES[((n % 12) + 12) % 12] + (n / 12 - 1)
        }
    }
}
