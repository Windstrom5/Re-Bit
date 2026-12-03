package com.windstrom5.rebit.desktop.library

import com.windstrom5.rebit.desktop.audio.DesktopDecoders
import com.windstrom5.rebit.desktop.audio.NativeAudio
import com.windstrom5.rebit.desktop.settings.AppDirs
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.playback.AiffHeader
import com.windstrom5.rebit.playback.dsd.DsdContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A local file, or a streaming track (path `stream://provider/id`). */
data class Track(
    val path: String,
    val title: String,
    val artist: String,
    val album: String?,
    val trackNo: Int,
    val durationMs: Long,
    val format: AudioFileFormat?,
    val sampleRate: Int,
    val bits: Int,
    val channels: Int,
    val modified: Long = 0,
) {
    val qualityLabel: String
        get() = when {
            format?.isDsd == true -> "DSD${sampleRate / 44_100}"
            sampleRate <= 0 -> format?.label.orEmpty()
            bits > 0 -> "$bits/${khz(sampleRate)}"
            else -> "${khz(sampleRate)} kHz"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("path", path).put("title", title).put("artist", artist).put("album", album ?: JSONObject.NULL)
        .put("track", trackNo).put("durationMs", durationMs).put("format", format?.name ?: JSONObject.NULL)
        .put("rate", sampleRate).put("bits", bits).put("channels", channels).put("modified", modified)

    companion object {
        fun khz(rate: Int) = if (rate % 1000 == 0) "${rate / 1000}" else String.format(java.util.Locale.US, "%.1f", rate / 1000.0)

        fun fromJson(o: JSONObject) = Track(
            path = o.getString("path"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album").takeIf { it.isNotEmpty() && !o.isNull("album") },
            trackNo = o.optInt("track"),
            durationMs = o.optLong("durationMs"),
            format = AudioFileFormat.entries.firstOrNull { it.name == o.optString("format") },
            sampleRate = o.optInt("rate"),
            bits = o.optInt("bits"),
            channels = o.optInt("channels", 2),
            modified = o.optLong("modified"),
        )
    }
}

data class ScanState(val running: Boolean = false, val scanned: Int = 0, val found: Int = 0, val current: String? = null)

/**
 * The local library: every audio file under the chosen folders, with tags from the Windows
 * property system (the same metadata Explorer shows) and the format read from the file
 * itself for DSD / AIFF, which Windows doesn't describe. Kept in %APPDATA%\Re-Bit\library.json
 * so the app opens instantly; a rescan only re-reads files that changed.
 */
class Library(private val indexFile: File = File(AppDirs.root, "library.json")) {

    private val _tracks = MutableStateFlow(load())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    suspend fun rescan(folders: List<String>) = withContext(Dispatchers.IO) {
        if (_scan.value.running) return@withContext
        _scan.value = ScanState(running = true)
        val known = _tracks.value.associateBy { it.path }
        val result = mutableListOf<Track>()
        var scanned = 0
        try {
            for (root in folders.map(::File).filter { it.isDirectory }) {
                root.walkTopDown()
                    .onFail { _, _ -> }
                    .filter { it.isFile && it.extension.lowercase() in DesktopDecoders.EXTENSIONS }
                    .forEach { f ->
                        scanned++
                        val old = known[f.absolutePath]
                        val t = if (old != null && old.modified == f.lastModified()) old else readTrack(f)
                        if (t != null) result += t
                        if (scanned % 25 == 0) _scan.value = ScanState(true, scanned, result.size, f.name)
                    }
            }
            val sorted = result.sortedWith(compareBy({ it.artist.lowercase() }, { it.album?.lowercase() }, { it.trackNo }, { it.title.lowercase() }))
            _tracks.value = sorted
            save(sorted)
        } finally {
            _scan.value = ScanState(running = false, scanned = scanned, found = result.size)
        }
    }

    private fun readTrack(f: File): Track? {
        val format = DesktopDecoders.formatOf(f) ?: return null
        val tags = try { JSONObject(NativeAudio.readTags(f.absolutePath)) } catch (_: Throwable) { JSONObject() }
        var rate = tags.optInt("sampleRate")
        var bits = tags.optInt("bits")
        var channels = tags.optInt("channels", 2)
        var duration = tags.optLong("durationMs")
        when (format) {
            AudioFileFormat.DSF, AudioFileFormat.DFF -> f.inputStream().buffered().use { DsdContainer.parse(it) }?.let {
                rate = it.dsdRateHz; bits = 1; channels = it.channels; duration = it.durationMs
            }
            AudioFileFormat.AIFF -> f.inputStream().buffered().use { AiffHeader.parse(it) }?.let {
                rate = it.sampleRateHz; bits = it.bitDepth; channels = it.channels
                if (it.sampleRateHz > 0) duration = it.frames * 1000L / it.sampleRateHz
            }
            else -> Unit
        }
        // Windows reports lossy files' "sample size" as 0 or 16; only lossless depth is meaningful.
        if (!format.isLossless) bits = 0
        return Track(
            path = f.absolutePath,
            title = tags.optString("title").ifEmpty { f.nameWithoutExtension },
            artist = tags.optString("artist").ifEmpty { tags.optString("albumArtist").ifEmpty { "Unknown artist" } },
            album = tags.optString("album").ifEmpty { f.parentFile?.name },
            trackNo = tags.optInt("track"),
            durationMs = duration,
            format = format,
            sampleRate = rate,
            bits = bits,
            channels = channels,
            modified = f.lastModified(),
        )
    }

    private fun load(): List<Track> = try {
        if (!indexFile.isFile) emptyList() else {
            val a = JSONArray(indexFile.readText())
            (0 until a.length()).map { Track.fromJson(a.getJSONObject(it)) }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun save(tracks: List<Track>) {
        try {
            indexFile.writeText(JSONArray(tracks.map { it.toJson() }).toString())
        } catch (_: Exception) {
        }
    }
}
