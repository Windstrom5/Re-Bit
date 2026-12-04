package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import com.windstrom5.rebit.desktop.karaoke.DesktopKaraoke
import com.windstrom5.rebit.desktop.karaoke.StemChoice
import com.windstrom5.rebit.karaoke.KaraokeResult
import com.windstrom5.rebit.karaoke.KaraokeScorer
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.karaoke.PitchTracker

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KaraokeScreen(model: AppModel) {
    val k = model.karaoke
    val s by k.state.collectAsState()
    val p by model.player.state.collectAsState()
    LaunchedEffect(p.current) { k.choose(p.current) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Karaoke", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)

        val song = s.song
        if (song == null) {
            Panel { Text("Play a song from the Library, then come back here to sing it.", color = TextSecondary) }
        } else Panel(title = "Song") {
            Text(song.title, color = TextPrimary, fontWeight = FontWeight.SemiBold)
            Text(song.artist, color = TextSecondary, fontSize = 13.sp)
            val stems = s.stems
            when {
                s.separating != null -> {
                    Text("Separating vocals, drums, bass and other… ${(s.separating!! * 100).toInt()}%", color = TextSecondary, fontSize = 13.sp)
                    LinearProgressIndicator(progress = { s.separating!! }, modifier = Modifier.fillMaxWidth())
                }
                stems?.complete != true -> {
                    Text("First time: the song is split into 4 stems on this PC (about 10 s per minute of music). It's kept for next time.", color = TextSecondary, fontSize = 13.sp)
                    Button(onClick = k::prepare) { Text("Prepare for karaoke") }
                }
                else -> Text("Ready: ${s.guide?.notes?.size ?: 0} melody notes", color = StatusGood, fontSize = 13.sp)
            }
            s.error?.let { Text(it, color = StatusError, fontSize = 13.sp) }
        }

        if (s.stems?.complete == true) {
            Panel(title = "Listen to") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StemChoice.entries.forEach { c ->
                        FilterChip(selected = s.playing == c && p.playing, onClick = { k.play(c) }, label = { Text(c.label) })
                    }
                }
            }

            Panel(title = "Sing") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.singing) OutlinedButton(onClick = k::finishSong) { Text("Finish") }
                    else Button(onClick = k::sing, enabled = s.guide?.notes?.isNotEmpty() == true) { Text("Sing from the start") }
                    if (s.singing) LiveScore(k)
                }
                s.micError?.let { Text(it, color = StatusError, fontSize = 13.sp) }
                PitchLane(s.guide, k::positionMs, k::trace, s.latencyMs)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Delay ${s.latencyMs} ms", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.width(110.dp))
                    Slider(
                        value = s.latencyMs.toFloat(),
                        onValueChange = { k.setLatency((it / 10).toLong() * 10) },
                        valueRange = 0f..600f,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text("If your dots land after the bars, raise the delay. Bluetooth headphones need about 300–400 ms.", color = TextTertiary, fontSize = 12.sp)
            }
        }

        s.result?.let { ResultPanel(it, onAgain = k::sing, onClose = k::dismissResult) }
    }
}

@Composable
private fun LiveScore(k: DesktopKaraoke) {
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    frame
    val live = k.live() ?: return
    val note = live.singerMidi?.let { PitchTracker.midiName(it) } ?: "–"
    Text("%.3f".format(live.scoreSoFar), color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, style = Tabular)
    Text("you: $note", color = TextSecondary, fontSize = 13.sp)
    live.lastJudgement?.let { Chip(it.label, if (it.ordinal <= 1) StatusGood else StatusWarn) }
    if (live.combo > 1) Text("combo ${live.combo}", color = Accent, fontSize = 13.sp)
}

private const val PAST_MS = 2_000L
private const val FUTURE_MS = 4_000L

/** Melody bars scrolling right to left, a "now" line, and the singer's pitch as dots. */
@Composable
private fun PitchLane(guide: MelodyGuide?, positionMs: () -> Long, trace: () -> List<Pair<Long, Float>>, latencyMs: Long) {
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    Canvas(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(10.dp)).background(SurfacePanelHigh)) {
        frame
        val now = positionMs() - latencyMs
        val from = now - PAST_MS
        val span = (PAST_MS + FUTURE_MS).toFloat()
        val range = guide?.range
        val lo = (range?.start ?: 55f) - 3f
        val hi = (range?.endInclusive ?: 72f) + 3f
        val centre = (lo + hi) / 2
        fun x(t: Long) = (t - from) / span * size.width
        fun y(midi: Float) = size.height * (1f - (midi - lo) / (hi - lo))
        val barH = (size.height / (hi - lo)).coerceIn(4f, 14f)
        for (n in guide?.between(from, now + FUTURE_MS).orEmpty()) {
            val active = now in n.startMs..n.endMs
            drawRoundRect(
                color = if (active) Accent else Accent.copy(alpha = 0.4f),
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
            val onPitch = target != null && KaraokeScorer.foldedCents(folded, target) <= 50f
            drawCircle(if (onPitch) StatusGood else StatusWarn, radius = 3.5f, center = Offset(x(t), y(folded)))
        }
    }
}

@Composable
private fun ResultPanel(r: KaraokeResult, onAgain: () -> Unit, onClose: () -> Unit) {
    Panel(title = "Your score") {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("%.3f".format(r.score), color = TextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Bold, style = Tabular)
            Text(r.rank, color = if (r.rank == "S" || r.rank == "A") StatusGood else Accent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "Pitch ${r.pitchPercent}% · Steadiness ${r.stabilityPercent}% · Long tones ${r.longTones} · Vibrato ${r.vibratos} · " +
                "Perfect notes ${r.notesPerfect}/${r.notesSung} · Max combo ${r.maxCombo}",
            color = TextSecondary, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAgain) { Text("Sing again") }
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
    }
}
