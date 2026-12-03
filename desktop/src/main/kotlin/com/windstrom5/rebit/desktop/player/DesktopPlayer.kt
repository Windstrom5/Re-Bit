package com.windstrom5.rebit.desktop.player

import com.windstrom5.rebit.desktop.audio.AudioControl
import com.windstrom5.rebit.desktop.audio.DesktopDecoders
import com.windstrom5.rebit.desktop.audio.FileSourceOpener
import com.windstrom5.rebit.desktop.audio.MfDecoder
import com.windstrom5.rebit.desktop.audio.NativeAudio
import com.windstrom5.rebit.desktop.audio.OutputDevices
import com.windstrom5.rebit.desktop.audio.OutputTarget
import com.windstrom5.rebit.desktop.library.Track
import com.windstrom5.rebit.desktop.settings.DesktopSettings
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.playback.AudioDecoder
import com.windstrom5.rebit.playback.DsdDecoder
import com.windstrom5.rebit.playback.dsd.DsdContainer
import com.windstrom5.rebit.playback.dsp.LevelMeter
import com.windstrom5.rebit.streaming.StreamSourceResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** What the native output reports it actually opened (WASAPI/ASIO "describe"). */
data class OutputInfo(val api: String, val mode: String, val device: String, val rate: Int, val deviceBits: Int, val detail: String, val latencyMs: Double) {
    companion object {
        fun parse(json: String): OutputInfo {
            val o = JSONObject(json)
            val detail = o.optString("sampleType").ifEmpty {
                if (o.optBoolean("float")) "float${o.optInt("container")}" else "${o.optInt("deviceBits")}-in-${o.optInt("container")}"
            }
            return OutputInfo(o.optString("api"), o.optString("mode"), o.optString("device"), o.optInt("rate"),
                o.optInt("deviceBits"), detail, o.optDouble("latencyMs", 0.0))
        }
    }
}

data class PlayerState(
    val queue: List<Track> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val paused: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val source: SourceFormat? = null,
    val plan: OutputPlan? = null,
    val output: OutputInfo? = null,
    val dspStages: List<String> = emptyList(),
    val dropouts: Long = 0,
    val status: String? = null,
    val error: String? = null,
) {
    val current: Track? get() = queue.getOrNull(index)
}

/**
 * The desktop playback engine. One engine thread decodes, runs the DSP chain when needed and
 * writes into the native output's ring (blocking while it's full); every open / start / stop
 * / close goes through [AudioControl]'s thread, as ASIO requires.
 *
 * Gapless: when the next track wants the same output (same API, rate, depth, channels, DSD
 * mode), the output stays open and the next track's samples follow the last ones in the ring.
 */
class DesktopPlayer(
    private val settings: () -> DesktopSettings,
    private val devices: () -> OutputDevices,
    private val target: () -> OutputTarget,
    private val streams: StreamSourceResolver,
) {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    val meter = LevelMeter()

    private sealed interface Cmd {
        data class Play(val queue: List<Track>, val index: Int) : Cmd
        data object Toggle : Cmd
        data class Seek(val ms: Long) : Cmd
        data class Jump(val delta: Int) : Cmd
        data object Stop : Cmd
        data object Reopen : Cmd
    }

    private val commands = LinkedBlockingQueue<Cmd>()

    fun play(queue: List<Track>, index: Int) = commands.put(Cmd.Play(queue, index))
    fun togglePause() = commands.put(Cmd.Toggle)
    fun seek(ms: Long) = commands.put(Cmd.Seek(ms))
    fun next() = commands.put(Cmd.Jump(+1))
    fun previous() = commands.put(Cmd.Jump(-1))
    fun stop() = commands.put(Cmd.Stop)
    /** Output, DSD mode or DSP changed: re-plan the current track from where it is. */
    fun reopen() = commands.put(Cmd.Reopen)

    // ── engine-thread state ────────────────────────────────────────────────────────────────

    private class Output(val handle: Long, val key: String, val plan: OutputPlan)

    private var output: Output? = null
    private var started = false
    private var decoder: AudioDecoder? = null
    private var plan: OutputPlan? = null
    private var dsp: DspChain? = null
    private var decodedBits = 0
    private var decodedChannels = 2
    private var paused = false
    private var trackStartMs = 0L
    /** Ring frames written before the current track's first sample (gapless position base). */
    private var framesBase = 0L
    private var framesWritten = 0L
    private var lastUiUpdate = 0L
    private val buf = ByteArray(64 * 1024)

    init {
        Thread(::engine, "rebit-playback").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
    }

    private fun engine() {
        while (true) {
            try {
                val active = decoder != null && !paused
                val cmd = if (active) commands.poll() else commands.poll(250, TimeUnit.MILLISECONDS)
                if (cmd != null) {
                    handle(cmd)
                    continue
                }
                if (active) pump() else if (output != null) publishPosition(force = true)
            } catch (t: Throwable) {
                fail(t.message ?: t.toString())
            }
        }
    }

    private fun handle(cmd: Cmd) {
        when (cmd) {
            is Cmd.Play -> {
                _state.update { it.copy(queue = cmd.queue, index = cmd.index, error = null) }
                startTrack(cmd.index, 0L, keepOutput = false)
            }
            Cmd.Toggle -> {
                val out = output
                if (decoder == null) {
                    val s = _state.value
                    if (s.index >= 0) startTrack(s.index, s.positionMs, keepOutput = false)
                    return
                }
                paused = !paused
                if (out != null) NativeAudio.setPaused(out.handle, paused)
                _state.update { it.copy(paused = paused, playing = !paused) }
            }
            is Cmd.Seek -> {
                if (decoder == null) return
                val ms = cmd.ms.coerceAtLeast(0)
                output?.let { o ->
                    AudioControl.call { NativeAudio.stop(o.handle) }
                    NativeAudio.flush(o.handle)
                    started = false
                    framesBase = NativeAudio.stats(o.handle)[0]
                    framesWritten = framesBase
                }
                decoder?.seek(ms)
                dsp = plan?.let { p -> if (p.dsp) newDsp(p) else null }
                trackStartMs = ms
                _state.update { it.copy(positionMs = ms) }
            }
            is Cmd.Jump -> {
                val s = _state.value
                if (cmd.delta < 0 && s.positionMs > 3_000) {
                    handle(Cmd.Seek(0))
                    return
                }
                val next = s.index + cmd.delta
                if (next in s.queue.indices) {
                    _state.update { it.copy(index = next) }
                    startTrack(next, 0L, keepOutput = false)
                }
            }
            Cmd.Stop -> {
                closeDecoder()
                closeOutput()
                paused = false
                _state.update { it.copy(playing = false, paused = false, positionMs = 0, plan = null, output = null, dspStages = emptyList()) }
            }
            Cmd.Reopen -> {
                val s = _state.value
                if (decoder != null && s.index >= 0) startTrack(s.index, s.positionMs, keepOutput = false)
            }
        }
    }

    /** Decodes one chunk and writes it to the output; advances the queue at the end. */
    private fun pump() {
        val dec = decoder ?: return
        val out = output ?: return
        val n = dec.read(buf)
        if (n < 0) {
            dsp?.flush()?.let { if (it.isNotEmpty()) write(out, it, it.size) }
            onTrackEnd()
            return
        }
        if (n == 0) return
        val p = out.plan
        val chain = dsp
        if (chain != null) {
            val processed = chain.process(buf, n, decodedBits)
            write(out, processed, processed.size)
        } else {
            if (!p.nativeDsd && p.dsdOutput == null) meter.measurePcm(buf, n, decodedBits, decodedChannels)
            write(out, buf, n)
        }
        if (!started && framesWritten - framesBase >= p.framesPerSecond / 5) startOutput(out)
        publishPosition(force = false)
        checkHealth(out)
    }

    private fun write(out: Output, data: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val w = NativeAudio.write(out.handle, data, off, len - off)
            if (w <= 0) return
            off += w
        }
        val p = out.plan
        val frameBytes = p.channels * (p.openBits / 8)
        framesWritten += (len / frameBytes).toLong() * (if (p.nativeDsd) 2 else 1)
    }

    private fun startOutput(out: Output) {
        AudioControl.call { NativeAudio.start(out.handle) }
        started = true
        _state.update { it.copy(playing = true, paused = false, status = null) }
    }

    private fun onTrackEnd() {
        val s = _state.value
        val next = s.index + 1
        if (next in s.queue.indices) {
            _state.update { it.copy(index = next) }
            startTrack(next, 0L, keepOutput = true)
            return
        }
        output?.let { o ->
            if (!started) startOutput(o)
            NativeAudio.drain(o.handle, 10_000)
        }
        closeDecoder()
        closeOutput()
        _state.update { it.copy(playing = false, paused = false, positionMs = it.durationMs) }
    }

    /**
     * Opens [index]'s decoder and an output for it. With [keepOutput] (gapless) the open output
     * is reused when it fits the new track; otherwise what's queued drains first.
     */
    private fun startTrack(index: Int, startMs: Long, keepOutput: Boolean) {
        closeDecoder()
        paused = false
        val track = _state.value.queue.getOrNull(index) ?: return
        _state.update { it.copy(status = "Opening ${track.title}…", error = null, durationMs = track.durationMs) }

        val path = if (StreamSourceResolver.isStreamUri(track.path)) {
            _state.update { it.copy(status = "Buffering ${track.title}…") }
            runBlocking { streams.resolve(track.path) }.fileUri
        } else track.path
        val file = File(path)
        val format = DesktopDecoders.formatOf(file) ?: AudioFileFormat.FLAC

        val cfg = settings()
        val src: SourceFormat
        var probe: AudioDecoder? = null
        if (format.isDsd) {
            val info = file.inputStream().buffered().use { DsdContainer.parse(it) }
                ?: throw IllegalStateException("Not a supported DSF/DFF file")
            src = SourceFormat(info.dsdRateHz / 16, 24, info.channels, dsdRate = info.dsdRateHz)
        } else {
            probe = DesktopDecoders.create(format)
            val f = probe.open(path)
            src = SourceFormat(f.sampleRateHz, f.bitDepth, f.channels)
        }

        val plans = OutputPlanner.plan(src, target(), devices(), cfg.dspActive, cfg.dsdMode)
        val errors = mutableListOf<String>()
        for (p in plans) {
            val dec: AudioDecoder = if (src.isDsd) DsdDecoder(FileSourceOpener, p.dsdOutput ?: DsdDecoder.Output.PCM) else probe!!
            val decoded = try {
                if (src.isDsd) dec.open(path) else null
            } catch (e: Exception) {
                errors += e.message.orEmpty(); continue
            }
            val key = outputKey(p)
            val reuse = keepOutput && output?.key == key
            if (!reuse) {
                output?.let { o -> if (keepOutput && started) NativeAudio.drain(o.handle, 10_000) }
                closeOutput()
                val handle = try {
                    openOutput(p, cfg)
                } catch (e: IllegalStateException) {
                    errors += e.message.orEmpty()
                    if (src.isDsd) dec.close()
                    continue
                }
                output = Output(handle, key, p)
                started = false
                framesBase = 0
                framesWritten = 0
            } else {
                framesBase = framesWritten
            }
            decoder = dec
            plan = p
            decodedBits = decoded?.bitDepth ?: src.bits
            decodedChannels = decoded?.channels ?: src.channels
            val decodedRate = decoded?.sampleRateHz ?: src.rate
            dsp = if (p.dsp) newDsp(p, decodedRate) else null
            if (startMs > 0) dec.seek(startMs)
            trackStartMs = startMs
            val out = output!!
            val info = runCatching { OutputInfo.parse(NativeAudio.describe(out.handle)) }.getOrNull()
            _state.update {
                it.copy(
                    index = index, source = src, plan = p, output = info, dspStages = dsp?.stages.orEmpty(),
                    positionMs = startMs, status = null, error = null,
                    durationMs = track.durationMs.takeIf { d -> d > 0 } ?: ((dec as? MfDecoder)?.durationMs ?: 0),
                )
            }
            return
        }
        probe?.close()
        closeOutput()
        fail("No output accepted this track: ${errors.distinct().joinToString("; ").ifEmpty { "unknown error" }}")
    }

    private fun newDsp(p: OutputPlan, decodedRate: Int = _state.value.source?.let { s -> if (s.isDsd) 88_200 else s.rate } ?: p.openRate) =
        DspChain(decodedRate, p.openRate, p.channels, p.openBits, settings, meter)

    private fun openOutput(p: OutputPlan, cfg: DesktopSettings): Long = AudioControl.call {
        when (val t = target()) {
            is OutputTarget.Asio -> NativeAudio.openAsio(t.driver, p.openRate, p.openBits, p.channels, p.nativeDsd)
            is OutputTarget.WasapiExclusive ->
                if (p.label.contains("shared")) NativeAudio.openWasapi(t.deviceId, false, p.openRate, p.openBits, p.channels, 40)
                else NativeAudio.openWasapi(t.deviceId, true, p.openRate, p.openBits, p.channels, cfg.bufferMs)
            is OutputTarget.WasapiShared -> NativeAudio.openWasapi(t.deviceId, false, p.openRate, p.openBits, p.channels, maxOf(cfg.bufferMs, 40))
        }
    }

    private fun outputKey(p: OutputPlan) = "${target().key}|${p.openRate}|${p.openBits}|${p.channels}|${p.nativeDsd}|${p.label.contains("shared")}"

    private fun publishPosition(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastUiUpdate < 100) return
        lastUiUpdate = now
        val out = output ?: return
        val stats = NativeAudio.stats(out.handle)
        val played = (stats[0] - framesBase).coerceAtLeast(0)
        val ms = trackStartMs + played * 1000 / out.plan.framesPerSecond
        _state.update { it.copy(positionMs = ms, dropouts = stats[1]) }
    }

    /** ASIO reset request or an unplugged WASAPI device: reopen where we are. */
    private fun checkHealth(out: Output) {
        if (NativeAudio.stats(out.handle)[3] == 1L) {
            val pos = _state.value.positionMs
            closeOutput()
            startTrack(_state.value.index, pos, keepOutput = false)
        }
    }

    private fun closeDecoder() {
        try { decoder?.close() } catch (_: Exception) {}
        decoder = null
        dsp = null
    }

    private fun closeOutput() {
        val o = output ?: return
        output = null
        started = false
        try {
            NativeAudio.abortWrites(o.handle)
            AudioControl.call {
                NativeAudio.stop(o.handle)
                NativeAudio.close(o.handle)
            }
        } catch (_: Exception) {
        }
    }

    private fun fail(message: String) {
        closeDecoder()
        closeOutput()
        _state.update { it.copy(playing = false, paused = false, status = null, error = message) }
    }
}
