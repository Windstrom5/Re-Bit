package com.windstrom5.rebit.desktop.player

import com.windstrom5.rebit.desktop.settings.DesktopSettings
import com.windstrom5.rebit.domain.model.DitherMode
import com.windstrom5.rebit.playback.dsp.DitherQuantizer
import com.windstrom5.rebit.playback.dsp.LevelMeter
import com.windstrom5.rebit.playback.dsp.PcmCodec
import com.windstrom5.rebit.playback.dsp.PeakLimiter
import com.windstrom5.rebit.playback.dsp.SincResampler
import com.windstrom5.rebit.playback.dsp.TenBandBiquadEqualizer
import kotlin.math.pow

/**
 * The desktop signal chain when a track can't go out untouched, built from the same classes
 * as the Android engine: integer PCM -> float -> preamp + volume -> 10-band EQ -> sinc
 * resampler -> peak limiter -> dithered quantizer -> integer PCM at the output depth.
 *
 * Gain and EQ follow [settings] live, so sliders work while playing.
 */
class DspChain(
    private val inRate: Int,
    private val outRate: Int,
    private val channels: Int,
    private val outBits: Int,
    private val settings: () -> DesktopSettings,
    val meter: LevelMeter,
) {
    private val first = settings()
    private val eq = if (channels == 2) TenBandBiquadEqualizer(inRate) else null
    private val resampler = if (inRate != outRate) SincResampler(channels, inRate, outRate, first.resamplerQuality) else null
    private val limiter = PeakLimiter(channels, outRate)
    private val quantizer = DitherQuantizer(outBits, channels, if (outBits >= 32) DitherMode.OFF else first.ditherMode, outRate)
    private var lastGains: List<Float>? = null

    val stages: List<String> = buildList {
        add("Gain")
        if (eq != null) add("EQ")
        if (resampler != null) add("Resample ${inRate / 1000.0}→${outRate / 1000.0} kHz")
        add("Limiter")
        add(if (outBits >= 32) "32-bit" else "Dither ${first.ditherMode.label} → $outBits-bit")
    }

    fun process(bytes: ByteArray, length: Int, inBits: Int): ByteArray {
        val s = settings()
        val samples = PcmCodec.toFloat(bytes, length, inBits)
        val gain = 10f.pow(s.preampDb / 20f) * s.volume * s.volume // squared: a natural-feeling volume curve
        if (gain != 1f) for (i in samples.indices) samples[i] *= gain
        if (eq != null) {
            if (s.eqGains !== lastGains) {
                eq.setGains(s.eqGains)
                lastGains = s.eqGains
            }
            eq.processStereo(samples)
        }
        return finish(resampler?.process(samples) ?: samples)
    }

    /** End of stream: the resampler's last filter taps. */
    fun flush(): ByteArray = resampler?.flush()?.let(::finish) ?: ByteArray(0)

    private fun finish(out: FloatArray): ByteArray {
        limiter.process(out, out.size)
        meter.measure(out, out.size, channels)
        return PcmCodec.fromFloat(out, out.size, outBits, channels, quantizer, dither = true)
    }
}
