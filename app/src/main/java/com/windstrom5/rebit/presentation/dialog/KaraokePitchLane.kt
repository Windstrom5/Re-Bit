package com.windstrom5.rebit.presentation.dialog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.windstrom5.rebit.karaoke.KaraokeResult
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.presentation.theme.HifiBrass
import com.windstrom5.rebit.presentation.theme.SignalBlue
import com.windstrom5.rebit.presentation.theme.StatusError
import com.windstrom5.rebit.presentation.theme.StatusGood
import com.windstrom5.rebit.presentation.theme.SurfacePanelHigh
import com.windstrom5.rebit.presentation.theme.TelemetryFontFamily
import com.windstrom5.rebit.presentation.theme.TextPrimary
import com.windstrom5.rebit.presentation.theme.TextSecondary
import com.windstrom5.rebit.presentation.theme.TextTertiary

private const val PAST_MS = 2_000L
private const val FUTURE_MS = 4_000L

/**
 * The karaoke-machine pitch lane: the song's melody as bars scrolling right to left,
 * a "now" line, and the singer's pitch as a trace (green on the note, brass off it).
 * The singer's trace is moved by octaves next to the melody, matching how it's scored.
 */
@Composable
fun KaraokePitchLane(
    guide: MelodyGuide?,
    positionMs: () -> Long,
    trace: () -> List<Pair<Long, Float>>,
    latencyMs: Long,
    modifier: Modifier = Modifier,
) {
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(120.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SurfacePanelHigh.copy(alpha = 0.5f))
            .semantics { contentDescription = "Pitch guide: melody bars and your singing" }
    ) {
        frame // redraw every frame
        val now = positionMs() - latencyMs
        val from = now - PAST_MS
        val span = (PAST_MS + FUTURE_MS).toFloat()
        val notes = guide?.between(from, now + FUTURE_MS).orEmpty()
        val range = guide?.range
        val lo = (range?.start ?: 55f) - 3f
        val hi = (range?.endInclusive ?: 72f) + 3f
        val centre = (lo + hi) / 2
        fun x(t: Long) = (t - from) / span * size.width
        fun y(midi: Float) = size.height * (1f - (midi - lo) / (hi - lo))
        val barH = (size.height / (hi - lo)).coerceIn(4f, 14f)

        for (n in notes) {
            val active = now in n.startMs..n.endMs
            drawRoundRect(
                color = if (active) SignalBlue else SignalBlue.copy(alpha = 0.45f),
                topLeft = Offset(x(n.startMs), y(n.midi) - barH / 2),
                size = Size((x(n.endMs) - x(n.startMs)).coerceAtLeast(2f), barH),
                cornerRadius = CornerRadius(barH / 2),
            )
        }
        val nowX = x(now)
        drawLine(TextTertiary, Offset(nowX, 0f), Offset(nowX, size.height), strokeWidth = 2f)

        for ((t, m) in trace()) {
            if (t < from || t > now) continue
            var folded = m
            while (folded - centre > 6f) folded -= 12f
            while (centre - folded > 6f) folded += 12f
            val target = guide?.at(t)?.midi
            val onPitch = target != null && foldedCents(folded, target) <= 50f
            drawCircle(if (onPitch) StatusGood else HifiBrass, radius = 3.5f, center = Offset(x(t), y(folded)))
        }
    }
}

private fun foldedCents(a: Float, b: Float): Float {
    val d = (((a - b) * 100f) % 1200f + 1200f) % 1200f
    return if (d > 600f) 1200f - d else d
}

/** The end-of-song panel: score with 3 decimals, rank, breakdown, line grades. */
@Composable
fun KaraokeResultDialog(result: KaraokeResult, onDismiss: () -> Unit, onSingAgain: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onSingAgain) { Text("Sing again") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Your score") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "%.3f".format(result.score),
                        style = MaterialTheme.typography.displaySmall,
                        fontFamily = TelemetryFontFamily,
                        color = TextPrimary,
                    )
                    Spacer(Modifier.padding(horizontal = 6.dp))
                    Text(
                        result.rank,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = rankColor(result.rank),
                    )
                }
                ResultRow("Pitch accuracy", "${result.pitchPercent}%")
                ResultRow("Steadiness", "${result.stabilityPercent}%")
                ResultRow("Long tones", "${result.longTones}")
                ResultRow("Vibrato", "${result.vibratos}")
                ResultRow("Perfect notes", "${result.notesPerfect} of ${result.notesSung} sung")
                ResultRow("Best combo", "x${result.maxCombo}")
                if (result.lines.isNotEmpty()) {
                    val best = result.lines.maxBy { it.accuracyPercent }
                    val worst = result.lines.minBy { it.accuracyPercent }
                    Text("Best line: ${best.text.ifBlank { "#${best.index + 1}" }} (${best.accuracyPercent}%)",
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    Text("Practise: ${worst.text.ifBlank { "#${worst.index + 1}" }} (${worst.accuracyPercent}%)",
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }
        },
    )
}

@Composable
private fun ResultRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = TelemetryFontFamily, color = TextPrimary)
    }
}

private fun rankColor(rank: String): Color = when (rank) {
    "S" -> StatusGood
    "A" -> SignalBlue
    "B", "C" -> HifiBrass
    else -> StatusError
}

/** Latency presets for the "Audio delay" chips: label to milliseconds. */
val KaraokeLatencyPresets = listOf("Speaker / wired" to 150L, "Bluetooth" to 400L)
