package com.windstrom5.rebit.playback.ai

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.windstrom5.rebit.karaoke.KaraokeResult
import com.windstrom5.rebit.karaoke.KaraokeScorer
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.karaoke.PitchTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One completed lyric line's singing grade. */
data class LineScoreEntry(
    val lineIndex: Int,
    val text: String,
    val grade: String,
    val accuracyPercent: Int
)

/** Live state of karaoke scoring, for the Karaoke Studio card. */
data class KaraokeScoreState(
    val isMicActive: Boolean = false,
    val hasPermission: Boolean = false,
    val singerPitchHz: Float = 0f,
    val singerNote: String = "--",
    val targetNote: String = "--",
    val pitchDeltaCents: Float = 0f,
    val micLevel: Float = 0f,
    val currentGrade: String = "READY",
    val totalScore: Int = 0,
    val combo: Int = 0,
    val maxCombo: Int = 0,
    val notesHitCount: Int = 0,
    val totalNotesEvaluated: Int = 0,
    val currentLyricText: String = "",
    val currentLineAccuracyPercent: Int = 0,
    val lineScores: List<LineScoreEntry> = emptyList(),
    /** Score with 3 decimals, like a karaoke machine ("91.523"). */
    val scoreText: String = "0.000",
    /** Melody guide status: building it can take a while the first time. */
    val guideReady: Boolean = false,
    val guidePercent: Int = 0,
    val guideMessage: String = "",
    /** The end-of-song panel; null while singing. */
    val result: KaraokeResult? = null,
)

/**
 * Karaoke scoring on the phone: the mic goes through the shared [PitchTracker] and is
 * scored by [KaraokeScorer] against the song's [MelodyGuide] (its real vocal melody,
 * built from the vocal stem by [KaraokeGuideBuilder]).
 *
 * Playback position only ticks about every 500 ms, so [updatePlayback] keeps the last
 * position with its clock time and the mic thread interpolates between ticks.
 */
class KaraokeMicScorer {

    private val _scoreState = MutableStateFlow(KaraokeScoreState())
    val scoreState: StateFlow<KaraokeScoreState> = _scoreState.asStateFlow()

    @Volatile private var scorer: KaraokeScorer? = null
    @Volatile var guide: MelodyGuide? = null
        private set

    @Volatile private var basePositionMs = 0L
    @Volatile private var baseClockMs = 0L
    @Volatile private var playing = false

    @Volatile var latencyMs: Long = DEFAULT_LATENCY_MS
        set(value) {
            field = value
            scorer?.latencyMs = value
        }

    private var recordThread: Thread? = null
    @Volatile private var isRecording = false

    private var lineIndex = -1
    private var lineText = ""

    /** Where playback is now, interpolated between position ticks. */
    fun positionMs(): Long =
        if (playing) basePositionMs + (SystemClock.elapsedRealtime() - baseClockMs) else basePositionMs

    /** Call on every playback tick. */
    fun updatePlayback(positionMs: Long, isPlaying: Boolean) {
        basePositionMs = positionMs
        baseClockMs = SystemClock.elapsedRealtime()
        playing = isPlaying
    }

    /** Recent singer pitch (guide ms, MIDI) for the pitch lane. */
    fun trace(): List<Pair<Long, Float>> = scorer?.trace() ?: emptyList()

    fun setGuideProgress(p: GuideProgress) {
        if (p.guide != null) {
            guide = p.guide
            scorer = KaraokeScorer(p.guide, latencyMs)
        }
        _scoreState.update {
            it.copy(
                guideReady = p.guide != null || it.guideReady,
                guidePercent = p.percent,
                guideMessage = p.error?.let { e -> "Melody unavailable: $e" } ?: p.message,
            )
        }
    }

    /** A new song: drop the old guide and score. */
    fun clearGuide() {
        guide = null
        scorer = null
        lineIndex = -1
        _scoreState.update { KaraokeScoreState(isMicActive = it.isMicActive, hasPermission = it.hasPermission, result = it.result) }
    }

    fun setCurrentLyricLine(index: Int, text: String) {
        if (index == lineIndex) return
        val s = scorer
        if (s != null && lineIndex >= 0) {
            val acc = s.live().lineAccuracyPercent
            val entry = LineScoreEntry(lineIndex, lineText, gradeFor(acc), acc)
            _scoreState.update { it.copy(lineScores = (it.lineScores + entry).takeLast(MAX_LINE_HISTORY)) }
        }
        s?.setLine(index, text)
        lineIndex = index
        lineText = text
        _scoreState.update { it.copy(currentLyricText = text, currentLineAccuracyPercent = 0) }
    }

    /** The song ended (or the singer stopped): show the result panel. */
    fun finish() {
        val s = scorer ?: return
        val r = s.result()
        _scoreState.update { it.copy(result = r, scoreText = "%.3f".format(r.score), totalScore = r.score.toInt()) }
    }

    fun dismissResult() = _scoreState.update { it.copy(result = null) }

    fun start(context: Context) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            _scoreState.update { it.copy(isMicActive = false, hasPermission = false, currentGrade = "NEED MIC PERMISSION") }
            return
        }
        if (isRecording) return
        isRecording = true
        _scoreState.update { it.copy(isMicActive = true, hasPermission = true, currentGrade = "SING") }

        recordThread = Thread({ record() }, "KaraokeMic").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    private fun record() {
        val rate = 44_100
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        var rec: AudioRecord? = null
        try {
            @Suppress("MissingPermission") // checked in start()
            rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, (min * 2).coerceAtLeast(4096))
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                _scoreState.update { it.copy(isMicActive = false, currentGrade = "MIC ERROR") }
                return
            }
            val tracker = PitchTracker(rate, HOP_MS) { hz, rms -> onFrame(hz, rms) }
            rec.startRecording()
            val shorts = ShortArray(1024)
            val floats = FloatArray(1024)
            while (isRecording) {
                val n = rec.read(shorts, 0, shorts.size)
                if (n <= 0) continue
                for (i in 0 until n) floats[i] = shorts[i] / 32768f
                tracker.feed(floats, 0, n)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Karaoke mic failed: ${e.message}", e)
            _scoreState.update { it.copy(isMicActive = false, currentGrade = "MIC ERROR") }
        } finally {
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
        }
    }

    private var lastUiUpdate = 0L

    private fun onFrame(hz: Float, rms: Float) {
        val s = scorer
        if (s != null && playing) s.feed(positionMs(), hz)
        val now = SystemClock.elapsedRealtime()
        if (now - lastUiUpdate < UI_INTERVAL_MS) return
        lastUiUpdate = now

        val live = s?.live()
        _scoreState.update {
            it.copy(
                singerPitchHz = hz,
                singerNote = if (hz > 0f) PitchTracker.midiName(PitchTracker.hzToMidi(hz)) else "--",
                targetNote = live?.targetMidi?.let(PitchTracker::midiName) ?: "--",
                pitchDeltaCents = live?.centsOff ?: 0f,
                micLevel = (rms * 5f).coerceIn(0f, 1f),
                currentGrade = live?.lastJudgement?.label?.uppercase() ?: if (s == null) "NO MELODY YET" else "SING",
                totalScore = live?.scoreSoFar?.toInt() ?: 0,
                scoreText = live?.let { l -> "%.3f".format(l.scoreSoFar) } ?: "0.000",
                combo = live?.combo ?: 0,
                maxCombo = live?.maxCombo ?: 0,
                currentLineAccuracyPercent = live?.lineAccuracyPercent ?: 0,
            )
        }
    }

    fun stop() {
        isRecording = false
        recordThread?.join(500)
        recordThread = null
        _scoreState.update { it.copy(isMicActive = false, currentGrade = "STOPPED") }
    }

    /** Start the song's score over (same guide). */
    fun resetScore() {
        guide?.let { scorer = KaraokeScorer(it, latencyMs) }
        lineIndex = -1
        _scoreState.update {
            it.copy(
                totalScore = 0, scoreText = "0.000", combo = 0, maxCombo = 0, currentGrade = "READY",
                currentLyricText = "", currentLineAccuracyPercent = 0, lineScores = emptyList(), result = null,
            )
        }
    }

    companion object {
        private const val TAG = "KaraokeMicScorer"
        private const val HOP_MS = 20
        private const val UI_INTERVAL_MS = 80L
        const val MAX_LINE_HISTORY = 50
        /** Speaker/wired output + mic input on a typical phone. Bluetooth needs ~250 more. */
        const val DEFAULT_LATENCY_MS = 150L

        fun gradeFor(accuracy: Int): String = when {
            accuracy >= 85 -> "PERFECT"
            accuracy >= 65 -> "GREAT"
            accuracy >= 40 -> "GOOD"
            else -> "MISS"
        }
    }
}
