package com.windstrom5.rebit.desktop.player

import com.windstrom5.rebit.desktop.audio.OutputDevices
import com.windstrom5.rebit.desktop.audio.OutputTarget
import com.windstrom5.rebit.playback.DsdDecoder

/** How DSD files reach the DAC. */
enum class DsdMode(val label: String, val description: String) {
    NATIVE("Native DSD", "ASIO only: the driver's own DSD mode, falling back to DoP"),
    DOP("DoP", "DSD over PCM: bit-perfect DSD for DACs that unpack DoP"),
    PCM("Convert to PCM", "24-bit / 88.2 kHz PCM, for any DAC (not bit-perfect)"),
}

/** What the decoder delivers: a PCM stream ([dsdRate] 0) or a DSD file. */
data class SourceFormat(val rate: Int, val bits: Int, val channels: Int, val dsdRate: Int = 0) {
    val isDsd get() = dsdRate > 0
}

/**
 * One way to play a track on the chosen output.
 *
 * @param dsdOutput how the DSD decoder runs (null for PCM files).
 * @param openRate / openBits what the native output is opened with: the DSD rate for native
 *   DSD, otherwise the PCM rate and the depth Java writes.
 * @param dsp whether Java's DSP chain runs (decoded rate/depth -> openRate/openBits).
 * @param framesPerSecond ring frames per second, for the playback position.
 */
data class OutputPlan(
    val dsdOutput: DsdDecoder.Output?,
    val openRate: Int,
    val openBits: Int,
    val channels: Int,
    val nativeDsd: Boolean,
    val dsp: Boolean,
    val bitPerfect: Boolean,
    val framesPerSecond: Int,
    val label: String,
)

/**
 * Picks, in order of preference, how a track should go to the output. The player opens the
 * first plan the device accepts; ASIO drivers only reveal their rates when asked, so ASIO
 * plans are tried in turn.
 *
 * Bit-perfect means no DSP, the file's own rate, and a depth the device carries without
 * losing a bit: WASAPI exclusive or ASIO only. Shared mode always goes through the mixer.
 */
object OutputPlanner {

    private val STANDARD_RATES = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)

    fun plan(src: SourceFormat, target: OutputTarget, devices: OutputDevices, dspWanted: Boolean, dsdMode: DsdMode): List<OutputPlan> {
        val plans = mutableListOf<OutputPlan>()
        if (src.isDsd) {
            val dopRate = src.dsdRate / 16
            val dsdName = "DSD${src.dsdRate / 44_100}"
            if (!dspWanted && target is OutputTarget.Asio && dsdMode == DsdMode.NATIVE) {
                plans += OutputPlan(DsdDecoder.Output.DOP, src.dsdRate, 24, src.channels, nativeDsd = true, dsp = false,
                    bitPerfect = true, framesPerSecond = src.dsdRate / 8, label = "$dsdName native")
            }
            val dopOk = when (target) {
                is OutputTarget.Asio -> true
                is OutputTarget.WasapiExclusive -> caps(target, devices)[dopRate]?.any { it >= 24 } == true
                is OutputTarget.WasapiShared -> false // the mixer would destroy the DoP markers
            }
            if (!dspWanted && dsdMode != DsdMode.PCM && dopOk) {
                plans += OutputPlan(DsdDecoder.Output.DOP, dopRate, 24, src.channels, nativeDsd = false, dsp = false,
                    bitPerfect = true, framesPerSecond = dopRate, label = "$dsdName DoP")
            }
            // DSD converted to 24-bit / 88.2 kHz PCM, then like any PCM source (never bit-perfect).
            val pcm = SourceFormat(88_200, 24, src.channels)
            plans += pcmPlans(pcm, target, devices, dspWanted = true).map {
                it.copy(dsdOutput = DsdDecoder.Output.PCM, bitPerfect = false, label = "$dsdName → PCM · ${it.label}")
            }
            return plans
        }
        return pcmPlans(src, target, devices, dspWanted)
    }

    private fun pcmPlans(src: SourceFormat, target: OutputTarget, devices: OutputDevices, dspWanted: Boolean): List<OutputPlan> {
        val plans = mutableListOf<OutputPlan>()
        fun direct() = OutputPlan(null, src.rate, src.bits, src.channels, nativeDsd = false, dsp = false,
            bitPerfect = true, framesPerSecond = src.rate, label = "${fmt(src.bits, src.rate)} bit-perfect")
        fun processed(rate: Int, bits: Int) = OutputPlan(null, rate, bits, src.channels, nativeDsd = false, dsp = true,
            bitPerfect = false, framesPerSecond = rate,
            label = if (rate == src.rate) "${fmt(bits, rate)} DSP" else "${khz(src.rate)} → ${fmt(bits, rate)} resampled")

        when (target) {
            is OutputTarget.WasapiShared -> plans += sharedPlan(src, target.deviceId, devices)
            is OutputTarget.WasapiExclusive -> {
                val caps = caps(target, devices)
                val atRate = caps[src.rate].orEmpty()
                if (!dspWanted && atRate.any { it >= src.bits }) plans += direct()
                if (atRate.isNotEmpty()) plans += processed(src.rate, bestBits(atRate))
                for (rate in resampleOrder(src.rate, caps.keys).take(3)) plans += processed(rate, bestBits(caps.getValue(rate)))
                // Exclusive refused (another app holds it, or Windows forbids it): still play.
                plans += sharedPlan(src, target.deviceId, devices).copy(label = "exclusive unavailable · shared")
            }
            is OutputTarget.Asio -> {
                if (!dspWanted) plans += direct()
                plans += processed(src.rate, 24)
                for (rate in resampleOrder(src.rate, STANDARD_RATES.toSet()).take(6)) plans += processed(rate, 24)
            }
        }
        return plans.distinct()
    }

    private fun sharedPlan(src: SourceFormat, deviceId: String, devices: OutputDevices): OutputPlan {
        val dev = devices.wasapi.firstOrNull { it.id == deviceId } ?: devices.wasapi.firstOrNull { it.isDefault }
        val rate = dev?.mixRate?.takeIf { it > 0 } ?: 48_000
        return OutputPlan(null, rate, 24, src.channels, nativeDsd = false, dsp = true, bitPerfect = false,
            framesPerSecond = rate, label = "Windows mixer ${khz(rate)} kHz")
    }

    private fun caps(target: OutputTarget.WasapiExclusive, devices: OutputDevices): Map<Int, Set<Int>> =
        devices.wasapi.firstOrNull { it.id == target.deviceId }?.exclusive.orEmpty()

    /** 24 first (every DAC's native depth), then 32, then 16. */
    fun bestBits(bits: Set<Int>): Int = when {
        24 in bits -> 24
        32 in bits -> 32
        else -> 16
    }

    /**
     * Rates to resample to when the source's own rate isn't accepted: the same family first
     * (44.1 kHz multiples for 44.1 kHz material) since that's the gentler conversion, the
     * nearest rate at or above the source before anything below it.
     */
    fun resampleOrder(srcRate: Int, supported: Set<Int>): List<Int> {
        val family = if (srcRate % 11_025 == 0) 44_100 else 48_000
        val others = supported - srcRate
        val same = others.filter { it % family == 0 }
        val diff = others - same.toSet()
        fun ordered(rates: Collection<Int>) = rates.filter { it >= srcRate }.sorted() + rates.filter { it < srcRate }.sortedDescending()
        return ordered(same) + ordered(diff)
    }

    private fun khz(rate: Int) = if (rate % 1000 == 0) "${rate / 1000}" else String.format(java.util.Locale.US, "%.1f", rate / 1000.0)
    private fun fmt(bits: Int, rate: Int) = "$bits/${khz(rate)}"
}
