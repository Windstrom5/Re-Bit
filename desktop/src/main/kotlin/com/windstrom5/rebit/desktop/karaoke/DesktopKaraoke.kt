package com.windstrom5.rebit.desktop.karaoke

import com.windstrom5.rebit.desktop.library.Track
import com.windstrom5.rebit.desktop.player.DesktopPlayer
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.karaoke.KaraokeResult
import com.windstrom5.rebit.karaoke.KaraokeScorer
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.karaoke.PitchTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine

/** What can be played from a separated song. "Original" is the untouched file. */
enum class StemChoice(val label: String, val file: String?) {
    ORIGINAL("Original", null),
    INSTRUMENTAL("Karaoke (no vocals)", "instrumental"),
    VOCALS("Vocals", "vocals"),
    DRUMS("Drums", "drums"),
    BASS("Bass", "bass"),
    OTHER("Other", "other"),
}

data class KaraokeState(
    val song: Track? = null,
    val stems: SongStems? = null,
    val separating: Float? = null,        // 0..1 while separating
    val error: String? = null,
    val playing: StemChoice? = null,
    val singing: Boolean = false,
    val micError: String? = null,
    val result: KaraokeResult? = null,
    val latencyMs: Long = 150,
) {
    val guide: MelodyGuide? get() = stems?.takeIf { it.complete }?.melody
}

/**
 * Desktop karaoke: separates the song with [StemCache], plays any stem through the normal
 * (bit-perfect capable) player, and scores the mic against the vocal's melody.
 */
class DesktopKaraoke(private val player: DesktopPlayer, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(KaraokeState())
    val state: StateFlow<KaraokeState> = _state.asStateFlow()

    @Volatile private var scorer: KaraokeScorer? = null
    @Volatile private var mic: TargetDataLine? = null
    private var separation: Job? = null

    // The player publishes its position every 100 ms; interpolate between updates.
    @Volatile private var lastPos = 0L
    @Volatile private var lastPosAt = 0L
    @Volatile private var advancing = false
    @Volatile private var sawPlaying = false

    init {
        scope.launch {
            player.state.collect { p ->
                lastPos = p.positionMs
                lastPosAt = System.nanoTime()
                val s = _state.value
                val ours = s.stems != null && p.current?.path?.let { isOurs(it, s) } == true
                advancing = ours && p.playing && !p.paused
                // The play command lands a moment after sing(); end only after the song really ran.
                if (s.singing) {
                    if (advancing) sawPlaying = true else if (sawPlaying && !p.playing) finishSong()
                }
            }
        }
    }

    private fun isOurs(path: String, s: KaraokeState) =
        path == s.song?.path || File(path).parentFile == s.stems?.dir

    fun positionMs(): Long =
        if (advancing) lastPos + (System.nanoTime() - lastPosAt) / 1_000_000 else lastPos

    fun trace(): List<Pair<Long, Float>> = scorer?.trace().orEmpty()

    fun live() = scorer?.live()

    /** Picks [track] (the one in the player when it isn't already a stem of ours). */
    fun choose(track: Track?) {
        val s = _state.value
        if (track == null || isOurs(track.path, s)) return
        stopSinging()
        separation?.cancel()
        val stems = StemCache.forTrack(track)
        _state.value = KaraokeState(song = track, stems = stems, latencyMs = s.latencyMs)
    }

    fun prepare() {
        val song = _state.value.song ?: return
        if (_state.value.separating != null) return
        _state.update { it.copy(separating = 0f, error = null) }
        separation = scope.launch {
            try {
                var last = 0L
                val stems = StemCache.separate(song) { p ->
                    val now = System.currentTimeMillis()
                    if (now - last > 200) { last = now; _state.update { it.copy(separating = p) } }
                }
                _state.update { it.copy(stems = stems, separating = null) }
            } catch (e: Throwable) {
                _state.update { it.copy(separating = null, error = e.message ?: e.toString()) }
            }
        }
    }

    /** Switches what plays, keeping the position when the song is already going. */
    fun play(choice: StemChoice, fromStart: Boolean = false) {
        val s = _state.value
        val song = s.song ?: return
        val stems = s.stems?.takeIf { it.complete }
        val track = if (choice.file == null || stems == null) song else song.copy(
            path = stems.stem(choice.file).absolutePath,
            format = AudioFileFormat.WAV, sampleRate = 44_100, bits = 24, channels = 2,
        )
        val keep = if (fromStart || !advancing) 0L else positionMs()
        player.play(listOf(track), 0)
        if (keep > 0) player.seek(keep)
        _state.update { it.copy(playing = choice) }
    }

    fun setLatency(ms: Long) {
        scorer?.latencyMs = ms
        _state.update { it.copy(latencyMs = ms) }
    }

    /** Starts the instrumental from the top with the mic on. */
    fun sing() {
        val guide = _state.value.guide ?: return
        stopSinging()
        scorer = KaraokeScorer(guide, _state.value.latencyMs)
        sawPlaying = false
        val err = startMic()
        _state.update { it.copy(singing = err == null, micError = err, result = null) }
        if (err == null) play(StemChoice.INSTRUMENTAL, fromStart = true)
    }

    fun finishSong() {
        val r = scorer?.result()
        stopSinging()
        _state.update { it.copy(result = r) }
    }

    fun dismissResult() = _state.update { it.copy(result = null) }

    private fun stopSinging() {
        mic?.let { it.stop(); it.close() }
        mic = null
        _state.update { it.copy(singing = false) }
    }

    private fun startMic(): String? = try {
        val format = AudioFormat(MIC_RATE.toFloat(), 16, 1, true, false)
        val line = AudioSystem.getTargetDataLine(format)
        line.open(format, MIC_RATE / 10 * 2)
        line.start()
        mic = line
        Thread({ readMic(line) }, "karaoke-mic").apply { isDaemon = true }.start()
        null
    } catch (e: Exception) {
        "Microphone unavailable: ${e.message}. Check Windows Settings → Privacy → Microphone."
    }

    private fun readMic(line: TargetDataLine) {
        val tracker = PitchTracker(MIC_RATE, HOP_MS) { hz, _ ->
            if (advancing) scorer?.feed(positionMs(), hz)
        }
        val bytes = ByteArray(MIC_RATE / 50 * 2)
        val floats = FloatArray(bytes.size / 2)
        while (mic === line) {
            val n = line.read(bytes, 0, bytes.size)
            if (n <= 0) break
            val frames = n / 2
            for (i in 0 until frames) {
                floats[i] = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)) / 32768f
            }
            tracker.feed(floats, 0, frames)
        }
    }

    private companion object {
        const val MIC_RATE = 44_100
        const val HOP_MS = 20
    }
}
