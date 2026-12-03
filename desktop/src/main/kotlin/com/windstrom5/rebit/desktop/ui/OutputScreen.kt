package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import com.windstrom5.rebit.desktop.audio.AudioControl
import com.windstrom5.rebit.desktop.audio.NativeAudio
import com.windstrom5.rebit.desktop.audio.OutputTarget
import com.windstrom5.rebit.desktop.player.DsdMode
import kotlin.concurrent.thread

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OutputScreen(model: AppModel) {
    val devices by model.devices.collectAsState()
    val error by model.deviceError.collectAsState()
    val settings by model.settings.state.collectAsState()
    var panelError by remember { mutableStateOf<String?>(null) }
    val selected = settings.outputKey ?: OutputTarget.SYSTEM_DEFAULT.key

    fun select(t: OutputTarget) = model.updateSettings { it.copy(outputKey = t.key) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Output", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = model::refreshDevices) {
                Icon(Icons.Default.Refresh, null, Modifier.padding(end = 6.dp))
                Text("Rescan devices")
            }
        }
        Text(
            "Bit-perfect needs WASAPI exclusive or ASIO, with DSP off (Sound). Shared mode always goes through the Windows mixer.",
            color = TextSecondary,
        )
        error?.let { Text(it, color = StatusError) }

        Panel(title = "WASAPI") {
            OptionRow(
                selected = selected == OutputTarget.SYSTEM_DEFAULT.key,
                title = "System default · shared",
                subtitle = "Follows Windows' default device, through the mixer",
                onClick = { select(OutputTarget.SYSTEM_DEFAULT) },
            )
            devices.wasapi.forEach { d ->
                Spacer(Modifier.height(10.dp))
                Text(d.name + if (d.isDefault) "  (Windows default)" else "", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                Text("Mixer: ${khz(d.mixRate)} kHz · ${d.mixChannels} ch", color = TextTertiary, fontSize = 12.sp)
                val ex = OutputTarget.WasapiExclusive(d.id, d.name)
                OptionRow(
                    selected = selected == ex.key,
                    title = "Exclusive (bit-perfect)",
                    subtitle = if (d.exclusive.isEmpty()) "Refused: another app holds it, or exclusive mode is off in Windows Sound settings"
                    else "Takes the file's own rate and depth",
                    onClick = { select(ex) },
                )
                if (d.exclusive.isNotEmpty()) {
                    FlowRow(Modifier.padding(start = 48.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        d.exclusive.toSortedMap().forEach { (rate, bits) ->
                            Chip("${khz(rate)} kHz · ${bits.sorted().joinToString("/")}-bit", if (rate > 48_000) Accent else TextSecondary)
                        }
                    }
                }
                val sh = OutputTarget.WasapiShared(d.id, d.name)
                OptionRow(selected = selected == sh.key, title = "Shared", subtitle = "Through the Windows mixer at ${khz(d.mixRate)} kHz", onClick = { select(sh) })
            }
        }

        Panel(title = "ASIO") {
            if (devices.asio.isEmpty()) Text("No ASIO drivers installed. Your DAC maker's driver adds one.", color = TextSecondary)
            devices.asio.forEach { a ->
                val t = OutputTarget.Asio(a.name)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OptionRow(selected = selected == t.key, title = a.name, subtitle = "Straight to the driver: any rate it supports, native DSD if it has it",
                        onClick = { select(t) }, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        panelError = null
                        thread(isDaemon = true) {
                            try { AudioControl.call { NativeAudio.asioControlPanel(a.name) } } catch (e: Exception) { panelError = e.message }
                        }
                    }) {
                        Icon(Icons.Default.Tune, null, Modifier.padding(end = 6.dp))
                        Text("Control panel")
                    }
                }
            }
            panelError?.let { Text(it, color = StatusError, fontSize = 12.sp) }
        }

        Panel(title = "DSD") {
            DsdMode.entries.forEach { m ->
                OptionRow(selected = settings.dsdMode == m, title = m.label, subtitle = m.description, onClick = { model.updateSettings { it.copy(dsdMode = m) } })
            }
        }

        Panel(title = "Buffer") {
            Text("Device period ${settings.bufferMs} ms (WASAPI). Lower is snappier; raise it if you hear dropouts. ASIO uses its own control panel.", color = TextSecondary, fontSize = 13.sp)
            Slider(
                value = settings.bufferMs.toFloat(),
                onValueChange = { v -> model.updateSettings { it.copy(bufferMs = v.toInt()) } },
                valueRange = 3f..100f,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun OptionRow(selected: Boolean, title: String, subtitle: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(if (selected) AccentDim.copy(alpha = 0.45f) else SurfacePanel, RoundedCornerShape(10.dp))
            .border(1.dp, if (selected) Accent.copy(alpha = 0.7f) else OutlineSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(4.dp))
        Column {
            Text(title, color = TextPrimary)
            if (subtitle != null) Text(subtitle, color = TextTertiary, fontSize = 12.sp)
        }
    }
}
