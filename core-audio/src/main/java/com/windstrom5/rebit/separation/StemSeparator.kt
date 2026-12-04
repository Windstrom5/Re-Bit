package com.windstrom5.rebit.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Runs Spleeter's U-Nets (exported by tools/export_spleeter_unet.py): [mix] is |STFT| of
 * one 512-frame patch, NHWC [1, 512, 1024, 2] flattened, index (t * 1024 + f) * 2 + c.
 * Returns one spectrogram per stem in the same layout, in [SpleeterStems] order.
 * ONNX Runtime on desktop, TFLite (GPU / NNAPI / CPU) on Android.
 */
fun interface UnetRunner {
    fun run(mix: FloatArray): List<FloatArray>
}

object SpleeterStems {
    val TWO = listOf("vocals", "accompaniment")
    val FOUR = listOf("vocals", "drums", "bass", "other")
}

/**
 * Spleeter's separation around the U-Net, the same maths as Deezer's graph: STFT with a
 * 4096-point periodic Hann window and hop 1024, 512-frame patches, soft masks
 * `(S_i² + ε/n) / (Σ S_j² + ε)`, inverse STFT with the same window and a 2/3 overlap gain.
 *
 * Two deliberate differences from Spleeter:
 * - Above bin 1024 (about 11 kHz at 44.1 kHz) Spleeter zeroes every stem. Here those bins
 *   go to the last stem (accompaniment / other), so stems still add up to the full mix and
 *   an instrumental keeps its top end.
 * - The signal is preceded by 3072 zeros (removed again), so the first 70 ms get full
 *   overlap-add instead of fading in.
 *
 * Streams: [feed] interleaved stereo at 44.1 kHz in any chunk size; [onOutput] receives
 * each stem's interleaved stereo as it's finished (about 12 s at a time); [finish] flushes.
 * Memory stays at one patch (~17 MB) whatever the song length.
 */
class StemSeparator(
    private val unet: UnetRunner,
    val stemCount: Int,
    private val onOutput: (stems: List<FloatArray>) -> Unit,
) {
    private val fft = Fft(N)
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }

    // Input, per channel, starting at absolute (padded) sample [inStart].
    private val input = arrayOf(FloatBuffer(), FloatBuffer())
    private var inStart = 0L

    // Overlap-add accumulators per stem and channel, starting at absolute sample [inStart].
    private val acc = Array(stemCount) { Array(2) { FloatArray(BLOCK + N) } }

    private var realSamples = 0L     // frames fed (per channel), excluding the lead-in pad

    private val specRe = Array(2) { Array(T) { FloatArray(BINS) } }
    private val specIm = Array(2) { Array(T) { FloatArray(BINS) } }
    private val mix = FloatArray(T * F * 2)
    private val re = FloatArray(N)
    private val im = FloatArray(N)

    init {
        input[0].add(FloatArray(PAD), PAD)
        input[1].add(FloatArray(PAD), PAD)
    }

    fun feed(interleaved: FloatArray, offset: Int = 0, length: Int = interleaved.size - offset) {
        val frames = length / 2
        val l = FloatArray(frames)
        val r = FloatArray(frames)
        for (i in 0 until frames) {
            l[i] = interleaved[offset + 2 * i]
            r[i] = interleaved[offset + 2 * i + 1]
        }
        input[0].add(l, frames)
        input[1].add(r, frames)
        realSamples += frames
        while (input[0].size >= NEEDED) processBlock()
    }

    fun finish() {
        val total = realSamples + PAD
        // Every output sample up to `total` needs all frames starting at or before it.
        while (inStart < total) {
            val missing = NEEDED - input[0].size
            if (missing > 0) {
                input[0].add(FloatArray(missing), missing)
                input[1].add(FloatArray(missing), missing)
            }
            processBlock()
        }
    }

    private fun processBlock() {
        for (c in 0..1) {
            val x = input[c].data
            for (t in 0 until T) {
                val base = t * H
                for (n in 0 until N) {
                    re[n] = x[base + n] * window[n]
                    im[n] = 0f
                }
                fft.transform(re, im)
                System.arraycopy(re, 0, specRe[c][t], 0, BINS)
                System.arraycopy(im, 0, specIm[c][t], 0, BINS)
                for (f in 0 until F) {
                    val a = re[f]
                    val b = im[f]
                    mix[(t * F + f) * 2 + c] = sqrt(a * a + b * b)
                }
            }
        }

        val stems = unet.run(mix)
        require(stems.size == stemCount) { "U-Net returned ${stems.size} stems, expected $stemCount" }
        val masks = Array(stemCount) { FloatArray(T * F * 2) }
        val epsShare = EPS / stemCount
        for (i in mix.indices) {
            var sum = EPS
            for (s in 0 until stemCount) sum += stems[s][i] * stems[s][i]
            for (s in 0 until stemCount) masks[s][i] = (stems[s][i] * stems[s][i] + epsShare) / sum
        }

        for (s in 0 until stemCount) {
            val residual = s == stemCount - 1
            for (c in 0..1) {
                val out = acc[s][c]
                for (t in 0 until T) {
                    val sr = specRe[c][t]
                    val si = specIm[c][t]
                    for (k in 0 until BINS) {
                        val m = if (k < F) masks[s][(t * F + k) * 2 + c] else if (residual) 1f else 0f
                        re[k] = sr[k] * m
                        im[k] = si[k] * m
                    }
                    for (k in BINS until N) {
                        re[k] = re[N - k]
                        im[k] = -im[N - k]
                    }
                    fft.transform(re, im, inverse = true)
                    val base = t * H
                    for (n in 0 until N) out[base + n] += re[n] * window[n] * OLA_GAIN
                }
            }
        }

        emit()
        input[0].drop(BLOCK)
        input[1].drop(BLOCK)
        inStart += BLOCK
        for (s in 0 until stemCount) for (c in 0..1) {
            val a = acc[s][c]
            System.arraycopy(a, BLOCK, a, 0, N)
            java.util.Arrays.fill(a, N, a.size, 0f)
        }
    }

    /** Sends this block's finished samples, minus the lead-in pad and anything past the end. */
    private fun emit() {
        val from = maxOf(inStart, PAD.toLong())
        val to = minOf(inStart + BLOCK, realSamples + PAD)
        if (to <= from) return
        val n = (to - from).toInt()
        val skip = (from - inStart).toInt()
        val outs = List(stemCount) { s ->
            val o = FloatArray(n * 2)
            for (i in 0 until n) {
                o[2 * i] = acc[s][0][skip + i] / N
                o[2 * i + 1] = acc[s][1][skip + i] / N
            }
            o
        }
        onOutput(outs)
    }

    /** A growable float queue with cheap front drops. */
    private class FloatBuffer {
        var data = FloatArray(NEEDED * 2)
        var size = 0

        fun add(src: FloatArray, count: Int) {
            if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
            System.arraycopy(src, 0, data, size, count)
            size += count
        }

        fun drop(count: Int) {
            System.arraycopy(data, count, data, 0, size - count)
            size -= count
        }
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        const val N = 4096
        const val H = 1024
        const val T = 512
        const val F = 1024
        const val BINS = N / 2 + 1
        private const val PAD = N - H
        private const val BLOCK = T * H                 // input samples one patch advances
        private const val NEEDED = (T - 1) * H + N      // samples one patch reads
        private const val EPS = 1e-10f
        private const val OLA_GAIN = 2f / 3f            // Σ hann² at 75 % overlap = 1.5
    }
}
