package com.windstrom5.rebit.separation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class StemSeparatorTest {

    private fun separate(x: FloatArray, stems: Int, chunk: Int = x.size, unet: UnetRunner): List<FloatArray> {
        val out = List(stems) { ArrayList<Float>() }
        val sep = StemSeparator(unet, stems) { parts -> parts.forEachIndexed { i, p -> p.forEach { out[i] += it } } }
        var o = 0
        while (o < x.size) {
            val n = minOf(chunk, x.size - o)
            sep.feed(x, o, n)
            o += n
        }
        sep.finish()
        return out.map { it.toFloatArray() }
    }

    private fun noise(seconds: Double, seed: Int = 7): FloatArray {
        val r = Random(seed)
        return FloatArray((seconds * StemSeparator.SAMPLE_RATE).toInt() * 2) { (r.nextFloat() - 0.5f) * 0.6f }
    }

    /** Pretends to be a U-Net: a random positive share of the mix per stem. */
    private fun randomUnet(stems: Int) = UnetRunner { mix ->
        val r = Random(mix.size)
        List(stems) { FloatArray(mix.size) { i -> mix[i] * r.nextFloat() } }
    }

    @Test
    fun fftRoundTrips() {
        val fft = Fft(64)
        val r = Random(1)
        val re = FloatArray(64) { r.nextFloat() }
        val im = FloatArray(64)
        val orig = re.copyOf()
        fft.transform(re, im)
        fft.transform(re, im, inverse = true)
        for (i in 0 until 64) assertEquals(orig[i], re[i] / 64, 1e-5f)
    }

    @Test
    fun stemsAddBackToTheMix() {
        val x = noise(15.0)   // more than one 512-frame patch
        val stems = separate(x, 4, unet = randomUnet(4))
        assertEquals(x.size, stems[0].size)
        var worst = 0f
        for (i in x.indices) worst = maxOf(worst, abs(stems.sumOf { it[i].toDouble() }.toFloat() - x[i]))
        assertTrue("max error $worst", worst < 1e-4f)
    }

    @Test
    fun chunkSizeDoesNotChangeTheResult() {
        val x = noise(13.0, seed = 3)
        val whole = separate(x, 2, unet = randomUnet(2))
        val chunked = separate(x, 2, chunk = 4410 * 2 + 6, unet = randomUnet(2))
        for (s in 0..1) assertArrayEquals(whole[s], chunked[s], 1e-6f)
    }

    @Test
    fun aStemThatOwnsEverythingGetsTheWholeSignal() {
        val rate = StemSeparator.SAMPLE_RATE
        val x = FloatArray(rate * 3 * 2) { i -> (0.4 * sin(2 * PI * 1000 * (i / 2) / rate)).toFloat() }
        val vocalsOnly = UnetRunner { mix -> listOf(mix.copyOf(), FloatArray(mix.size)) }
        val (vocals, rest) = separate(x, 2, unet = vocalsOnly)
        var vErr = 0f
        var rMax = 0f
        val edge = rate / 5 * 2   // the abrupt start and stop are broadband clicks: skip 0.2 s
        for (i in edge until x.size - edge) {
            vErr = maxOf(vErr, abs(vocals[i] - x[i]))
            rMax = maxOf(rMax, abs(rest[i]))
        }
        assertTrue("vocals error $vErr", vErr < 1e-3f)
        assertTrue("accompaniment leak $rMax", rMax < 1e-3f)
    }

    @Test
    fun highBinsGoToTheLastStem() {
        val rate = StemSeparator.SAMPLE_RATE
        val x = FloatArray(rate * 2 * 2) { i -> (0.4 * sin(2 * PI * 15_000 * (i / 2) / rate)).toFloat() }
        val vocalsOnly = UnetRunner { mix -> listOf(mix.copyOf(), FloatArray(mix.size)) }
        val (vocals, rest) = separate(x, 2, unet = vocalsOnly)
        val mid = x.size / 2
        assertTrue("15 kHz should be in the accompaniment", abs(rest[mid] - x[mid]) < 1e-2f)
        assertTrue(abs(vocals[mid]) < 1e-2f)
    }
}
