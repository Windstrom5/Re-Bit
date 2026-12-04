package com.windstrom5.rebit.karaoke

import kotlin.math.abs

/**
 * Turns a vocal stem into a [MelodyGuide]: pitch every 10 ms, a 5-frame median to drop
 * octave blips, then runs of frames close in pitch become notes. Bleed and breaths are
 * kept out by a loudness gate relative to the stem's own level.
 *
 * Feed the whole stem (mono, any rate) in chunks, then call [finish].
 */
class MelodyExtractor(sampleRate: Int) {
    private val frames = ArrayList<Float>(30_000)   // MIDI per hop, NaN = unvoiced
    private val levels = ArrayList<Float>(30_000)
    private val tracker = PitchTracker(sampleRate, HOP_MS) { hz, rms ->
        frames += if (hz > 0f) PitchTracker.hzToMidi(hz) else Float.NaN
        levels += rms
    }

    fun feed(mono: FloatArray, offset: Int = 0, length: Int = mono.size - offset) =
        tracker.feed(mono, offset, length)

    fun finish(): MelodyGuide {
        val gate = loudnessGate()
        val midi = FloatArray(frames.size) { i -> if (levels[i] >= gate) frames[i] else Float.NaN }
        return MelodyGuide(segment(median(midi)))
    }

    /** A fifth of the stem's typical sung level (75th percentile of voiced frames). */
    private fun loudnessGate(): Float {
        val voiced = levels.filterIndexed { i, _ -> !frames[i].isNaN() }.sorted()
        if (voiced.isEmpty()) return Float.MAX_VALUE
        return voiced[(voiced.size * 3) / 4] * 0.2f
    }

    private fun median(m: FloatArray): FloatArray {
        val out = FloatArray(m.size)
        val win = FloatArray(MEDIAN)
        for (i in m.indices) {
            if (m[i].isNaN()) {
                out[i] = Float.NaN
                continue
            }
            var n = 0
            for (k in i - MEDIAN / 2..i + MEDIAN / 2) {
                val v = m.getOrNull(k) ?: continue
                if (!v.isNaN()) win[n++] = v
            }
            win.sort(0, n)
            out[i] = win[n / 2]
        }
        return out
    }

    private fun segment(m: FloatArray): List<GuideNote> {
        val notes = ArrayList<GuideNote>()
        var start = -1
        var gap = 0
        val run = ArrayList<Float>()

        fun close(endFrame: Int) {
            if (start >= 0 && (endFrame - start) * HOP_MS >= MIN_NOTE_MS) {
                val sorted = run.sorted()
                notes += GuideNote(start.toLong() * HOP_MS, endFrame.toLong() * HOP_MS, sorted[sorted.size / 2])
            }
            start = -1
            gap = 0
            run.clear()
        }

        for (i in m.indices) {
            val v = m[i]
            when {
                v.isNaN() -> if (start >= 0 && ++gap > MAX_GAP_FRAMES) close(i - gap + 1)
                start < 0 -> {
                    start = i
                    run += v
                }
                abs(v - run.sorted()[run.size / 2]) > NEW_NOTE_SEMITONES -> {
                    close(i - gap)
                    start = i
                    run += v
                }
                else -> {
                    gap = 0
                    run += v
                }
            }
        }
        close(m.size - gap)
        return notes
    }

    companion object {
        const val HOP_MS = 10
        private const val MEDIAN = 5
        private const val MIN_NOTE_MS = 90
        private const val MAX_GAP_FRAMES = 4         // 40 ms of dropout stays one note
        private const val NEW_NOTE_SEMITONES = 0.8f  // vibrato stays inside, a step starts a new note
    }
}
