package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel

@Composable
fun NowPlayingBar(model: AppModel, signalOpen: Boolean, onToggleSignal: () -> Unit) {
    val s by model.player.state.collectAsState()
    val settings by model.settings.state.collectAsState()
    var dragging by remember { mutableStateOf<Float?>(null) }
    val track = s.current

    Column(Modifier.fillMaxWidth().background(SurfaceInk).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.widthIn(min = 220.dp, max = 320.dp)) {
                Text(track?.title ?: "Nothing playing", color = TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track?.artist ?: "Pick a track in Library or Streaming", color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(16.dp))
            IconButton(onClick = model.player::previous) { Icon(Icons.Default.SkipPrevious, "Previous") }
            FilledIconButton(
                onClick = model.player::togglePause,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Accent, contentColor = TextOnAccent),
                modifier = Modifier.size(44.dp),
            ) { Icon(if (s.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (s.playing) "Pause" else "Play") }
            IconButton(onClick = model.player::next) { Icon(Icons.Default.SkipNext, "Next") }
            IconButton(onClick = model.player::stop) { Icon(Icons.Default.Stop, "Stop", tint = TextSecondary) }
            Spacer(Modifier.width(12.dp))
            Text(formatTime(dragging?.toLong() ?: s.positionMs), color = TextSecondary, fontSize = 12.sp, style = Tabular)
            Slider(
                value = (dragging ?: s.positionMs.toFloat()).coerceIn(0f, s.durationMs.coerceAtLeast(1).toFloat()),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { model.player.seek(it.toLong()) }; dragging = null },
                valueRange = 0f..s.durationMs.coerceAtLeast(1).toFloat(),
                enabled = s.durationMs > 0,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = OutlineStrong),
            )
            Text(formatTime(s.durationMs), color = TextSecondary, fontSize = 12.sp, style = Tabular)
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = onToggleSignal) {
                Icon(Icons.Default.GraphicEq, if (signalOpen) "Close signal view" else "Signal view", tint = if (signalOpen) Accent else TextSecondary)
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = if (settings.dspEnabled) TextSecondary else TextTertiary, modifier = Modifier.size(18.dp))
            if (settings.dspEnabled) {
                Slider(
                    value = settings.volume,
                    onValueChange = { v -> model.updateSettings { it.copy(volume = v) } },
                    modifier = Modifier.width(120.dp),
                    colors = SliderDefaults.colors(thumbColor = TextPrimary, activeTrackColor = TextSecondary, inactiveTrackColor = OutlineStrong),
                )
            } else {
                Text(" DAC volume", color = TextTertiary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        SignalPathRow(model)
    }
}

/** One line under the transport: bit-perfect or not, then file → output → device. */
@Composable
fun SignalPathRow(model: AppModel) {
    val s by model.player.state.collectAsState()
    val buffer by model.streaming.buffer.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val plan = s.plan
        when {
            s.error != null -> Text(s.error!!, color = StatusError, fontSize = 12.sp, maxLines = 2)
            buffer != null -> Text("Buffering ${buffer!!.title}… ${(buffer!!.fraction * 100).toInt()}%", color = TextSecondary, fontSize = 12.sp, style = Tabular)
            s.status != null -> Text(s.status!!, color = TextSecondary, fontSize = 12.sp)
            plan != null -> {
                StatusDot(if (plan.bitPerfect) StatusGood else StatusWarn)
                Text(if (plan.bitPerfect) "Bit-perfect" else "Processed", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                val path = listOfNotNull(
                    s.source?.let(::sourceLabel),
                    s.output?.let { "${it.api} ${it.mode} ${outputFormatLabel(it.rate, it.detail, plan.nativeDsd)}" },
                    s.output?.device,
                ).joinToString("  ·  ")
                Text(path, color = TextSecondary, fontSize = 12.sp, style = Tabular, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (s.dropouts > 0) Text("${s.dropouts} dropouts", color = StatusError, fontSize = 12.sp, style = Tabular)
            }
            else -> Text("Output: ${model.target.label}", color = TextSecondary, fontSize = 12.sp)
        }
    }
}

fun khz(rate: Int) = if (rate % 1000 == 0) "${rate / 1000}" else String.format(java.util.Locale.US, "%.1f", rate / 1000.0)
