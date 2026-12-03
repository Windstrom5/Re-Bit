package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import com.windstrom5.rebit.desktop.player.PlayerState
import com.windstrom5.rebit.playback.dsp.LevelMeter
import java.util.Locale

/**
 * Audiophile mode: what happens to the samples between the file and the DAC, in plain rows,
 * plus peak / RMS meters. Everything shown comes from the player state and what the native
 * output reports it actually opened, never from the settings alone.
 */
@Composable
fun SignalView(model: AppModel) {
    val s by model.player.state.collectAsState()
    val track = s.current

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.widthIn(max = 880.dp).fillMaxWidth().padding(horizontal = 48.dp, vertical = 40.dp)) {
            if (track == null) {
                Text("Nothing playing", color = TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("Play a track to see its path from the file to your DAC.", color = TextSecondary, fontSize = 15.sp)
                return@Column
            }

            Text(track.title, color = TextPrimary, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Text(listOfNotNull(track.artist, track.album).joinToString(" — "), color = TextSecondary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

            Spacer(Modifier.height(40.dp))
            Verdict(s)

            Spacer(Modifier.height(32.dp))
            SignalRows(s, fileFormat = track.format?.label)

            Spacer(Modifier.height(40.dp))
            Text("Output level", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(16.dp))
            LevelMeters(model.player.meter, active = s.playing && !s.paused, measurable = s.plan?.let { !it.nativeDsd && it.dsdOutput == null } ?: true)
        }
    }
}

@Composable
private fun Verdict(s: PlayerState) {
    val plan = s.plan
    val (color, headline) = when {
        s.error != null -> StatusError to "Playback error"
        plan == null -> TextSecondary to (s.status ?: "Opening output…")
        plan.bitPerfect -> StatusGood to "Bit-perfect"
        else -> StatusWarn to "Processed"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color, Modifier.padding(end = 12.dp))
        Text(headline, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    }
    val detail = when {
        s.error != null -> s.error
        plan == null -> null
        plan.bitPerfect -> "The DAC receives the file's samples unchanged."
        else -> processedReasons(s).joinToString(". ", postfix = ".")
    }
    if (detail != null) {
        Spacer(Modifier.height(6.dp))
        Text(detail, color = TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(start = 19.dp))
    }
}

@Composable
private fun SignalRows(s: PlayerState, fileFormat: String?) {
    val src = s.source
    val o = s.output
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SignalRow("File", listOfNotNull(fileFormat, src?.let(::sourceLabel)).joinToString(" · ").ifEmpty { "—" })
        SignalRow("Processing", if (s.dspStages.isEmpty()) "None" else s.dspStages.joinToString(" → "))
        SignalRow("Output", o?.let { "${it.api} ${it.mode} · ${outputFormatLabel(it.rate, it.detail, s.plan?.nativeDsd == true)}" } ?: "—")
        SignalRow("Device", o?.let { "${it.device} · ${"%.1f".format(Locale.US, it.latencyMs)} ms latency" } ?: "—")
        if (s.dropouts > 0) SignalRow("Dropouts", "${s.dropouts}", StatusError)
    }
}

@Composable
private fun SignalRow(label: String, value: String, valueColor: Color = TextPrimary) {
    Row {
        Text(label, color = TextSecondary, fontSize = 14.sp, modifier = Modifier.width(132.dp).padding(top = 1.dp))
        Text(value, color = valueColor, fontSize = 16.sp, style = Tabular)
    }
}

/**
 * Peak and RMS per channel on a -60…0 dBFS scale, with a 1.5 s peak hold. Polls the meter once
 * per frame only while playing; the numbers show the held peak so they stay readable.
 */
@Composable
private fun LevelMeters(meter: LevelMeter, active: Boolean, measurable: Boolean) {
    if (!measurable) {
        Text("Native DSD goes to the DAC untouched, so there are no PCM levels to measure.", color = TextSecondary, fontSize = 14.sp)
        return
    }
    var levels by remember { mutableStateOf<LevelMeter.Levels?>(null) }
    val hold = remember { PeakHold(2) }
    var held by remember { mutableStateOf(FloatArray(2) { SILENCE_DB }) }

    LaunchedEffect(active) {
        if (!active) { levels = null; return@LaunchedEffect }
        var lastText = 0L
        while (true) {
            withFrameNanos { now ->
                val l = meter.snapshot()
                levels = l
                if (l != null) hold.update(l.peakDb, now)
                if (now - lastText > 100_000_000L) { held = hold.values.copyOf(); lastText = now }
            }
        }
    }

    val l = levels
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("L", "R").forEachIndexed { ch, name ->
            val peak = l?.peakDb?.getOrNull(ch) ?: SILENCE_DB
            val rms = l?.rmsDb?.getOrNull(ch) ?: SILENCE_DB
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.width(20.dp))
                Canvas(Modifier.weight(1f).height(10.dp)) {
                    drawRect(OutlineSubtle, size = size)
                    drawRect(Accent.copy(alpha = 0.45f), size = Size(size.width * meterFraction(peak), size.height))
                    drawRect(Accent, size = Size(size.width * meterFraction(rms), size.height))
                    val holdX = size.width * meterFraction(hold.values[ch])
                    if (holdX > 0f) drawRect(if (hold.values[ch] >= 0f) StatusError else TextPrimary, Offset(holdX - 2f, 0f), Size(2f, size.height))
                }
                Text(dbLabel(held[ch]), color = if (held[ch] >= 0f) StatusError else TextPrimary, fontSize = 13.sp, style = Tabular,
                    modifier = Modifier.width(96.dp).padding(start = 12.dp))
            }
        }
        Row {
            Spacer(Modifier.width(20.dp))
            Canvas(Modifier.weight(1f).height(6.dp)) {
                SCALE_DB.forEach { db -> drawRect(TextTertiary, Offset(size.width * meterFraction(db) - 0.5f, 0f), Size(1f, size.height)) }
            }
            Spacer(Modifier.width(96.dp))
        }
        Row {
            Spacer(Modifier.width(20.dp))
            Box(Modifier.weight(1f)) {
                // Labels positioned by fraction of the bar width.
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                    SCALE_DB.forEach { db ->
                        Text(if (db == 0f) "0" else "${db.toInt()}", color = TextSecondary, fontSize = 11.sp, style = Tabular,
                            modifier = Modifier.padding(start = (maxWidth * meterFraction(db) - 8.dp).coerceAtLeast(0.dp)))
                    }
                }
            }
            Text("dBFS", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.width(96.dp).padding(start = 12.dp))
        }
        if (l?.clipped == true) Text("Clipping", color = StatusError, fontSize = 13.sp)
    }
}

internal const val SILENCE_DB = -90f
private const val FLOOR_DB = -60f
private val SCALE_DB = listOf(-60f, -40f, -20f, -10f, -6f, -3f, 0f)

/** Position on a linear-in-dB scale from -60 to 0 dBFS. */
internal fun meterFraction(db: Float): Float = ((db - FLOOR_DB) / -FLOOR_DB).coerceIn(0f, 1f)

internal fun dbLabel(db: Float): String = if (db <= FLOOR_DB) "−∞" else String.format(Locale.US, "%.1f", db).replace('-', '−')

/** Highest peak per channel, held for [holdNanos] before following the signal down again. */
internal class PeakHold(channels: Int, private val holdNanos: Long = 1_500_000_000L) {
    val values = FloatArray(channels) { SILENCE_DB }
    private val setAt = LongArray(channels)
    fun update(peakDb: FloatArray, now: Long) {
        for (i in values.indices) {
            val p = peakDb.getOrNull(i) ?: continue
            if (p >= values[i] || now - setAt[i] > holdNanos) { values[i] = p; setAt[i] = now }
        }
    }
}

internal fun sourceLabel(src: com.windstrom5.rebit.desktop.player.SourceFormat): String =
    if (src.isDsd) "DSD${src.dsdRate / 44_100} · ${String.format(Locale.US, "%.4f", src.dsdRate / 1_000_000.0).trimEnd('0').trimEnd('.')} MHz"
    else "${src.bits} bit · ${khz(src.rate)} kHz · ${channelsLabel(src.channels)}"

private fun channelsLabel(n: Int) = when (n) { 1 -> "mono"; 2 -> "stereo"; else -> "$n ch" }

internal fun outputFormatLabel(rate: Int, detail: String, nativeDsd: Boolean) =
    if (nativeDsd) "native DSD · ${khz(rate)} kHz" else "${khz(rate)} kHz · $detail"

/** Why a processed plan isn't bit-perfect, from what the player actually did. */
internal fun processedReasons(s: PlayerState): List<String> = buildList {
    val src = s.source
    val o = s.output
    if (src != null && o != null && !src.isDsd && src.rate != o.rate) add("Sample rate changes from ${khz(src.rate)} to ${khz(o.rate)} kHz")
    if (o != null && o.mode.equals("shared", ignoreCase = true)) add("Shared mode goes through the Windows mixer")
    val stages = s.dspStages.filterNot { it.startsWith("Resample") }
    if (stages.isNotEmpty()) add("DSP is on: ${stages.joinToString(", ")}")
    if (src != null && src.isDsd && s.plan?.nativeDsd == false && s.plan.dsdOutput == null) add("DSD is converted to PCM")
    if (isEmpty()) add("The samples are changed before they reach the DAC")
}
