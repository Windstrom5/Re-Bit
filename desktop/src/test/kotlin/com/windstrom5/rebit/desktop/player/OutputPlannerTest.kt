package com.windstrom5.rebit.desktop.player

import com.windstrom5.rebit.desktop.audio.AsioDriver
import com.windstrom5.rebit.desktop.audio.OutputDevices
import com.windstrom5.rebit.desktop.audio.OutputTarget
import com.windstrom5.rebit.desktop.audio.WasapiDevice
import com.windstrom5.rebit.playback.DsdDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputPlannerTest {

    private val dac = WasapiDevice(
        id = "dac", name = "USB DAC", isDefault = true, mixRate = 48_000, mixChannels = 2, mixBits = 32,
        exclusive = mapOf(
            44_100 to setOf(16, 24, 32), 48_000 to setOf(16, 24, 32), 88_200 to setOf(24, 32),
            96_000 to setOf(24, 32), 176_400 to setOf(24, 32), 192_000 to setOf(24, 32),
        ),
    )
    private val devices = OutputDevices(listOf(dac), listOf(AsioDriver("FiiO ASIO Driver")))
    private val exclusive = OutputTarget.WasapiExclusive("dac", "USB DAC")
    private val shared = OutputTarget.WasapiShared("dac", "USB DAC")
    private val asio = OutputTarget.Asio("FiiO ASIO Driver")

    @Test
    fun `a CD rip on WASAPI exclusive goes out untouched`() {
        val first = OutputPlanner.plan(SourceFormat(44_100, 16, 2), exclusive, devices, dspWanted = false, dsdMode = DsdMode.DOP).first()
        assertTrue(first.bitPerfect)
        assertFalse(first.dsp)
        assertEquals(44_100, first.openRate)
        assertEquals(16, first.openBits)
    }

    @Test
    fun `turning DSP on keeps the rate but is no longer bit-perfect`() {
        val first = OutputPlanner.plan(SourceFormat(96_000, 24, 2), exclusive, devices, dspWanted = true, dsdMode = DsdMode.DOP).first()
        assertFalse(first.bitPerfect)
        assertTrue(first.dsp)
        assertEquals(96_000, first.openRate)
        assertEquals(24, first.openBits)
    }

    @Test
    fun `a rate the DAC lacks is resampled within its family, upward first`() {
        val plans = OutputPlanner.plan(SourceFormat(352_800, 24, 2), exclusive, devices, dspWanted = false, dsdMode = DsdMode.DOP)
        assertFalse(plans.first().bitPerfect)
        assertEquals(176_400, plans.first().openRate) // 44.1 family, nothing above 352.8 -> highest below
        assertTrue(plans.first().dsp)
    }

    @Test
    fun `resample order prefers the same family, nearest above, then below`() {
        assertEquals(listOf(176_400, 44_100, 96_000, 48_000), OutputPlanner.resampleOrder(88_200, setOf(44_100, 48_000, 96_000, 176_400)))
        assertEquals(listOf(96_000, 192_000, 44_100), OutputPlanner.resampleOrder(48_000, setOf(44_100, 96_000, 192_000)))
    }

    @Test
    fun `a 24-bit file is never sent to a 16-bit-only rate as bit-perfect`() {
        val dev16 = dac.copy(exclusive = mapOf(44_100 to setOf(16)))
        val plans = OutputPlanner.plan(SourceFormat(44_100, 24, 2), exclusive, OutputDevices(listOf(dev16), emptyList()), false, DsdMode.DOP)
        assertFalse(plans.first().bitPerfect)
        assertEquals(16, plans.first().openBits) // dithered down by the DSP chain
    }

    @Test
    fun `shared mode always runs the mixer path at the mix rate`() {
        val plans = OutputPlanner.plan(SourceFormat(44_100, 16, 2), shared, devices, dspWanted = false, dsdMode = DsdMode.DOP)
        assertEquals(1, plans.size)
        assertFalse(plans[0].bitPerfect)
        assertEquals(48_000, plans[0].openRate)
    }

    @Test
    fun `exclusive falls back to shared when exclusive is refused`() {
        val plans = OutputPlanner.plan(SourceFormat(44_100, 16, 2), exclusive, devices, dspWanted = false, dsdMode = DsdMode.DOP)
        assertTrue(plans.last().label.contains("shared"))
    }

    @Test
    fun `DSD on ASIO tries native DSD, then DoP, then PCM conversion`() {
        val plans = OutputPlanner.plan(SourceFormat(176_400, 24, 2, dsdRate = 2_822_400), asio, devices, dspWanted = false, dsdMode = DsdMode.NATIVE)
        assertTrue(plans[0].nativeDsd)
        assertEquals(2_822_400, plans[0].openRate)
        assertEquals(2_822_400 / 8, plans[0].framesPerSecond)
        assertEquals(DsdDecoder.Output.DOP, plans[1].dsdOutput)
        assertEquals(176_400, plans[1].openRate)
        assertFalse(plans[1].nativeDsd)
        assertTrue(plans[1].bitPerfect)
        assertEquals(DsdDecoder.Output.PCM, plans[2].dsdOutput)
        assertFalse(plans[2].bitPerfect)
    }

    @Test
    fun `DoP on WASAPI exclusive needs the DoP carrier rate at 24 bits`() {
        val dsd64 = SourceFormat(176_400, 24, 2, dsdRate = 2_822_400)
        assertEquals(DsdDecoder.Output.DOP, OutputPlanner.plan(dsd64, exclusive, devices, false, DsdMode.DOP).first().dsdOutput)
        val dsd128 = SourceFormat(352_800, 24, 2, dsdRate = 5_644_800) // DoP needs 352.8 kHz: not offered
        assertEquals(DsdDecoder.Output.PCM, OutputPlanner.plan(dsd128, exclusive, devices, false, DsdMode.DOP).first().dsdOutput)
    }

    @Test
    fun `DSD never goes to the shared mixer as DoP`() {
        val plans = OutputPlanner.plan(SourceFormat(176_400, 24, 2, dsdRate = 2_822_400), shared, devices, false, DsdMode.DOP)
        assertTrue(plans.all { it.dsdOutput == DsdDecoder.Output.PCM && !it.bitPerfect })
    }

    @Test
    fun `DSP turns DSD into PCM, since DSD bits can't be processed`() {
        val plans = OutputPlanner.plan(SourceFormat(176_400, 24, 2, dsdRate = 2_822_400), asio, devices, dspWanted = true, dsdMode = DsdMode.NATIVE)
        assertTrue(plans.all { it.dsdOutput == DsdDecoder.Output.PCM })
    }
}
