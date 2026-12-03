package com.windstrom5.rebit.desktop.ui

import com.windstrom5.rebit.desktop.player.OutputInfo
import com.windstrom5.rebit.desktop.player.PlayerState
import com.windstrom5.rebit.desktop.player.SourceFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalViewTest {

    @Test
    fun meterScaleIsLinearInDbAndClamped() {
        assertEquals(0f, meterFraction(-90f), 0f)
        assertEquals(0f, meterFraction(-60f), 0f)
        assertEquals(0.5f, meterFraction(-30f), 1e-6f)
        assertEquals(1f, meterFraction(0f), 0f)
        assertEquals(1f, meterFraction(3f), 0f)
    }

    @Test
    fun dbLabelUsesTrueMinusAndInfinityBelowFloor() {
        assertEquals("−12.4", dbLabel(-12.44f))
        assertEquals("0.0", dbLabel(0f))
        assertEquals("−∞", dbLabel(-90f))
    }

    @Test
    fun peakHoldKeepsTheHighestPeakUntilItExpires() {
        val hold = PeakHold(2, holdNanos = 1_000)
        hold.update(floatArrayOf(-6f, -10f), now = 0)
        hold.update(floatArrayOf(-20f, -3f), now = 500)
        assertEquals(-6f, hold.values[0], 0f)   // lower peak inside the hold window is ignored
        assertEquals(-3f, hold.values[1], 0f)   // higher peak replaces at once
        hold.update(floatArrayOf(-20f, -20f), now = 1_200)
        assertEquals(-20f, hold.values[0], 0f)  // left expired (set at 0)
        assertEquals(-3f, hold.values[1], 0f)   // right was re-set at 500, still held
    }

    private fun out(rate: Int, mode: String) = OutputInfo("WASAPI", mode, "FiiO K7", rate, 24, "24-in-32", 10.0)

    @Test
    fun reasonsNameTheRateChangeTheMixerAndDsp() {
        val s = PlayerState(
            source = SourceFormat(44_100, 16, 2),
            output = out(48_000, "shared"),
            dspStages = listOf("Gain", "EQ", "Resample 44.1→48.0 kHz", "Limiter"),
        )
        val r = processedReasons(s)
        assertEquals("Sample rate changes from 44.1 to 48 kHz", r[0])
        assertEquals("Shared mode goes through the Windows mixer", r[1])
        assertEquals("DSP is on: Gain, EQ, Limiter", r[2])
        assertEquals(3, r.size)
    }

    @Test
    fun reasonsFallBackToAGenericLineWhenNothingSpecificApplies() {
        val r = processedReasons(PlayerState(source = SourceFormat(96_000, 24, 2), output = out(96_000, "exclusive")))
        assertEquals(listOf("The samples are changed before they reach the DAC"), r)
    }

    @Test
    fun labelsReadLikeTheHardware() {
        assertEquals("24 bit · 96 kHz · stereo", sourceLabel(SourceFormat(96_000, 24, 2)))
        assertTrue(sourceLabel(SourceFormat(0, 1, 2, dsdRate = 2_822_400)).startsWith("DSD64 · 2.8224 MHz"))
        assertEquals("44.1 kHz · 24-in-32", outputFormatLabel(44_100, "24-in-32", nativeDsd = false))
    }
}
