package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import com.windstrom5.rebit.domain.model.DitherMode
import com.windstrom5.rebit.domain.model.ResamplerQuality
import com.windstrom5.rebit.playback.dsp.TenBandBiquadEqualizer

@Composable
fun SoundScreen(model: AppModel) {
    val s by model.settings.state.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Sound", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)

        Panel(title = "Processing") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (s.dspEnabled) "DSP on" else "Bit-perfect", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (s.dspEnabled) "Volume, preamp and EQ apply. A track only leaves bit-perfect when one of them actually changes the sound."
                        else "Nothing touches the samples. Set the volume on your DAC or amp.",
                        color = TextSecondary, fontSize = 13.sp,
                    )
                }
                Switch(checked = s.dspEnabled, onCheckedChange = { on -> model.updateSettings { it.copy(dspEnabled = on) } })
            }
        }

        Panel(title = "Equalizer") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                TenBandBiquadEqualizer.FREQUENCIES.forEachIndexed { i, hz ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("%+.1f".format(s.eqGains[i]), color = if (s.eqGains[i] == 0f) TextSecondary else Accent, fontSize = 11.sp)
                        Slider(
                            value = s.eqGains[i],
                            onValueChange = { v ->
                                val snapped = (Math.round(v * 2) / 2f)
                                model.updateSettings { it.copy(eqGains = it.eqGains.toMutableList().also { g -> g[i] = snapped }) }
                            },
                            valueRange = -12f..12f,
                            enabled = s.dspEnabled,
                        )
                        Text(if (hz >= 1000) "${(hz / 1000).toInt()}k" else hz.toInt().toString(), color = TextTertiary, fontSize = 11.sp)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Preamp %+.1f dB".format(s.preampDb), color = TextSecondary, modifier = Modifier.width(130.dp))
                Slider(
                    value = s.preampDb,
                    onValueChange = { v -> model.updateSettings { it.copy(preampDb = Math.round(v * 2) / 2f) } },
                    valueRange = -12f..6f,
                    enabled = s.dspEnabled,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { model.updateSettings { it.copy(eqGains = List(10) { 0f }, preampDb = 0f) } }) { Text("Flat") }
            }
        }

        Panel(title = "Resampler") {
            Text("Used only when the output can't take the file's rate (or in shared mode).", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            ResamplerQuality.entries.forEach { q ->
                OptionRow(s.resamplerQuality == q, q.label, q.description, { model.updateSettings { it.copy(resamplerQuality = q) } })
                Spacer(Modifier.height(6.dp))
            }
        }

        Panel(title = "Dither") {
            Text("Applied when processed audio is reduced to the output's bit depth.", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            DitherMode.entries.forEach { d ->
                OptionRow(s.ditherMode == d, d.label, d.description, { model.updateSettings { it.copy(ditherMode = d) } })
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
