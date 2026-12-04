package com.windstrom5.rebit.karaoke

import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sqrt

/** How one guide note or lyric line went. */
enum class Judgement(val label: String) { PERFECT("Perfect"), GREAT("Great"), GOOD("Good"), MISS("Miss") }

data class LineResult(val index: Int, val text: String, val accuracyPercent: Int, val judgement: Judgement)

/** What the pitch lane and score panel show while singing. */
data class KaraokeLive(
    val targetMidi: Float?,          // the guide note now, null in a rest
    val singerMidi: Float?,          // what the mic hears, null when silent
    val centsOff: Float?,            // octave-folded distance to the target
    val lastJudgement: Judgement?,   // the most recently finished note
    val combo: Int,
    val maxCombo: Int,
    val scoreSoFar: Double,
    val lineAccuracyPercent: Int,
)

/** The end-of-song panel. */
data class KaraokeResult(
    val score: Double,               // 0..100, 3 decimals, like a karaoke machine
    val rank: String,
    val pitchPercent: Int,
    val stabilityPercent: Int,
    val longTones: Int,
    val vibratos: Int,
    val notesPerfect: Int,
    val notesSung: Int,
    val maxCombo: Int,
    val lines: List<LineResult>,
)

/**
 * Scores a singer against a [MelodyGuide], the way karaoke machines do: pitch accuracy
 * on every guide note, plus a small expression bonus for steady long tones and vibrato.
 *
 * The caller feeds one mic frame at a time with the playback position it belongs to.
 * [latencyMs] shifts the guide back by output + mic latency (Bluetooth needs more).
 * Pitch is octave-folded, so singing an octave down or up scores the same.
 * Thread-safe: frames come from the mic thread, lines and reads from the UI.
 */
class KaraokeScorer(private val guide: MelodyGuide, var latencyMs: Long = 150) {

    private class NoteTally {
        var heardMs = 0L        // guide time that has passed
        var credit = 0.0        // weighted on-pitch time
        val cents = ArrayList<Float>()
        val times = ArrayList<Long>()
        var finished = false
    }

    private val tallies = HashMap<GuideNote, NoteTally>()
    private var lastPos = -1L
    private var guideMs = 0L
    private var creditMs = 0.0
    private var combo = 0
    private var maxCombo = 0
    private var perfect = 0
    private var sung = 0
    private var longTones = 0
    private var vibratos = 0
    private var steadyNotes = 0
    private var steadyCandidates = 0
    private var lastJudgement: Judgement? = null
    private var live = KaraokeLive(null, null, null, null, 0, 0, 0.0, 0)

    private var lineIndex = -1
    private var lineText = ""
    private var lineGuideMs = 0L
    private var lineCredit = 0.0
    private val lines = ArrayList<LineResult>()

    private val trace = ArrayDeque<Pair<Long, Float>>()

    /** One mic frame: [positionMs] is where playback is now, [hz] 0 when silent. */
    @Synchronized
    fun feed(positionMs: Long, hz: Float) {
        val t = positionMs - latencyMs
        val dt = if (lastPos < 0 || positionMs < lastPos) 0L else minOf(positionMs - lastPos, MAX_STEP_MS)
        lastPos = positionMs
        val singer = if (hz > 0f) PitchTracker.hzToMidi(hz) else null
        if (singer != null) {
            trace.addLast(t to singer)
            while (trace.size > TRACE_POINTS) trace.removeFirst()
        }

        val note = pick(t, singer)
        var off: Float? = null
        if (note != null) {
            val tally = tallies.getOrPut(note) { NoteTally() }
            if (singer != null) {
                tally.cents += signedFoldedCents(singer, note.midi)
                tally.times += t
                off = abs(centre(tally, t))
            }
            if (dt > 0) {
                tally.heardMs += dt
                guideMs += dt
                lineGuideMs += dt
                if (off != null) {
                    val c = credit(off) * dt
                    tally.credit += c
                    creditMs += c
                    lineCredit += c
                }
            }
        }
        finishNotesBefore(t)
        live = KaraokeLive(
            targetMidi = guide.at(t)?.midi,
            singerMidi = singer,
            centsOff = off,
            lastJudgement = lastJudgement,
            combo = combo,
            maxCombo = maxCombo,
            scoreSoFar = scoreNow(),
            lineAccuracyPercent = if (lineGuideMs > 0) (100 * lineCredit / lineGuideMs).toInt() else 0,
        )
    }

    /** The lyric line playing now changed: closes the previous line's grade. */
    @Synchronized
    fun setLine(index: Int, text: String) {
        if (index == lineIndex) return
        closeLine()
        lineIndex = index
        lineText = text
    }

    @Synchronized fun live(): KaraokeLive = live

    /** Recent singer pitch as (guide ms, MIDI), oldest first, for drawing the trace. */
    @Synchronized fun trace(): List<Pair<Long, Float>> = trace.toList()

    /** Final result; call when the song ends. Finishes every note still open. */
    @Synchronized
    fun result(): KaraokeResult {
        finishNotesBefore(Long.MAX_VALUE)
        closeLine()
        val pitch = if (guideMs > 0) creditMs / guideMs else 0.0
        val stability = if (steadyCandidates > 0) steadyNotes.toDouble() / steadyCandidates else 0.0
        val score = total(pitch, stability)
        return KaraokeResult(
            score = score,
            rank = rank(score),
            pitchPercent = (pitch * 100).toInt(),
            stabilityPercent = (stability * 100).toInt(),
            longTones = longTones,
            vibratos = vibratos,
            notesPerfect = perfect,
            notesSung = sung,
            maxCombo = maxCombo,
            lines = lines.toList(),
        )
    }

    /** The guide note this frame is judged against: within ±[TIMING_SLACK_MS] of t, the
     *  closest in pitch when singing, so early or late entries still count. */
    private fun pick(t: Long, singer: Float?): GuideNote? {
        val near = guide.between(t - TIMING_SLACK_MS, t + TIMING_SLACK_MS)
        if (near.isEmpty()) return null
        if (singer == null) return guide.at(t)
        return near.minByOrNull { foldedCents(singer, it.midi) }
    }

    /** Mean offset over the last [CENTRE_MS]: judges the centre of a vibrato, not its swing. */
    private fun centre(tally: NoteTally, t: Long): Float {
        var sum = 0f
        var n = 0
        for (i in tally.times.indices.reversed()) {
            if (t - tally.times[i] > CENTRE_MS) break
            sum += tally.cents[i]
            n++
        }
        return sum / n
    }

    private fun finishNotesBefore(t: Long) {
        for ((note, tally) in tallies) {
            if (tally.finished || note.endMs + TIMING_SLACK_MS > t) continue
            tally.finished = true
            judge(note, tally)
        }
    }

    private fun judge(note: GuideNote, tally: NoteTally) {
        val ratio = if (tally.heardMs > 0) tally.credit / tally.heardMs else 0.0
        val j = when {
            ratio >= 0.85 -> Judgement.PERFECT
            ratio >= 0.65 -> Judgement.GREAT
            ratio >= 0.40 -> Judgement.GOOD
            else -> Judgement.MISS
        }
        lastJudgement = j
        if (tally.cents.isNotEmpty()) sung++
        if (j == Judgement.PERFECT) perfect++
        if (j == Judgement.MISS) combo = 0 else if (++combo > maxCombo) maxCombo = combo

        if (note.durationMs >= STEADY_NOTE_MS && tally.cents.size >= 10) {
            steadyCandidates++
            val vib = isVibrato(tally)
            if (vib) vibratos++
            if (vib || stdDev(tally.cents) <= STEADY_CENTS) steadyNotes++
            if (note.durationMs >= LONG_TONE_MS && ratio >= 0.7 && (vib || stdDev(tally.cents) <= STEADY_CENTS)) longTones++
        }
    }

    /** 4–8 Hz wobble of 30–200 cents peak to peak around the held pitch. */
    private fun isVibrato(tally: NoteTally): Boolean {
        val c = tally.cents
        val mean = c.average().toFloat()
        var crossings = 0
        for (i in 1 until c.size) if ((c[i - 1] - mean) * (c[i] - mean) < 0) crossings++
        val seconds = (tally.times.last() - tally.times.first()) / 1000.0
        if (seconds < 0.4) return false
        val rate = crossings / 2.0 / seconds
        val sorted = c.sorted()
        val depth = sorted[sorted.size * 9 / 10] - sorted[sorted.size / 10]
        return rate in 4.0..8.0 && depth in 30f..200f
    }

    private fun closeLine() {
        if (lineIndex >= 0 && lineGuideMs > 0) {
            val acc = (100 * lineCredit / lineGuideMs).toInt()
            val j = when {
                acc >= 85 -> Judgement.PERFECT
                acc >= 65 -> Judgement.GREAT
                acc >= 40 -> Judgement.GOOD
                else -> Judgement.MISS
            }
            lines += LineResult(lineIndex, lineText, acc, j)
        }
        lineIndex = -1
        lineGuideMs = 0
        lineCredit = 0.0
    }

    private fun scoreNow(): Double {
        val pitch = if (guideMs > 0) creditMs / guideMs else 0.0
        val stability = if (steadyCandidates > 0) steadyNotes.toDouble() / steadyCandidates else 0.0
        return total(pitch, stability)
    }

    /** 90 points for pitch, up to 10 for expression (steadiness, long tones, vibrato). */
    private fun total(pitch: Double, stability: Double): Double {
        val bonus = minOf(10.0, 5 * stability + 0.5 * minOf(longTones, 6) + 0.5 * minOf(vibratos, 4))
        val raw = if (pitch <= 0.0) 0.0 else 90 * pitch + bonus * pitch
        return round(raw.coerceIn(0.0, 100.0) * 1000) / 1000
    }

    companion object {
        private const val TIMING_SLACK_MS = 120L
        private const val CENTRE_MS = 160L
        private const val MAX_STEP_MS = 100L
        private const val TRACE_POINTS = 600
        private const val STEADY_NOTE_MS = 400L
        private const val LONG_TONE_MS = 900L
        private const val STEADY_CENTS = 25f

        /** Full credit inside 30 cents, none past 100. */
        internal fun credit(cents: Float): Double = when {
            cents <= 30f -> 1.0
            cents >= 100f -> 0.0
            else -> (100f - cents) / 70.0
        }

        /** Distance in cents ignoring octaves: 0..600. */
        internal fun foldedCents(a: Float, b: Float): Float = abs(signedFoldedCents(a, b))

        internal fun signedFoldedCents(a: Float, b: Float): Float {
            var d = ((a - b) * 100f) % 1200f
            if (d > 600f) d -= 1200f
            if (d < -600f) d += 1200f
            return d
        }

        private fun stdDev(v: List<Float>): Float {
            val m = v.average()
            return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toFloat()
        }

        fun rank(score: Double): String = when {
            score >= 95 -> "S"
            score >= 90 -> "A"
            score >= 80 -> "B"
            score >= 70 -> "C"
            else -> "D"
        }
    }
}
