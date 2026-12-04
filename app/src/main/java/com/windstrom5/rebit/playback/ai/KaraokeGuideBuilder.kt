package com.windstrom5.rebit.playback.ai

import android.content.Context
import android.net.Uri
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.domain.model.AudioTrackModel
import com.windstrom5.rebit.domain.model.KaraokeModeType
import com.windstrom5.rebit.karaoke.MelodyExtractor
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.playback.AudioDecoders
import com.windstrom5.rebit.playback.dsp.PcmCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File

/** Progress of building a song's melody guide; [guide] is set when done. */
data class GuideProgress(
    val percent: Int,
    val message: String,
    val guide: MelodyGuide? = null,
    val error: String? = null,
)

/**
 * Builds the karaoke melody guide for a track from its vocal stem, best source first:
 * a Demucs `_vocals` file next to the track, the on-device acapella already in the stem
 * cache, or a fresh on-device acapella (Spleeter when the track allows, DSP otherwise).
 * The guide is cached as `melody_<id>.txt` next to the stems, so each song is done once.
 */
class KaraokeGuideBuilder(
    private val context: Context,
    private val stemExtractor: AiStemExtractor?,
) {
    private val dir get() = File(context.externalCacheDir ?: context.cacheDir, "stem_cache").apply { mkdirs() }

    private fun cacheFile(trackId: Long) = File(dir, "melody_$trackId.txt")

    fun cached(trackId: Long): MelodyGuide? =
        cacheFile(trackId).takeIf { it.exists() }?.let { runCatching { MelodyGuide.decode(it.readText()) }.getOrNull() }

    fun build(track: AudioTrackModel): Flow<GuideProgress> = flow {
        cached(track.id)?.let {
            emit(GuideProgress(100, "Melody ready", it))
            return@flow
        }

        val external = ExternalStemResolver(context).resolve(track, KaraokeModeType.VOCAL_ISOLATION)
        val source: Pair<String, AudioFileFormat> = when {
            external != null -> external.uri to external.format
            else -> {
                var stem = stemExtractor?.getCachedStem(track.id, KaraokeModeType.VOCAL_ISOLATION)
                if (stem == null) {
                    val extractor = stemExtractor
                    if (extractor == null) {
                        emit(GuideProgress(0, "No vocal separator available", error = "no separator"))
                        return@flow
                    }
                    var failure: String? = null
                    extractor.extractStem(track, KaraokeModeType.VOCAL_ISOLATION).collect { p ->
                        if (p.error != null) failure = p.error
                        else emit(GuideProgress(p.progressPercent * 8 / 10, "Separating the vocal… ${p.progressPercent}%"))
                        if (p.isCompleted) stem = p.outputFile
                    }
                    if (failure != null) stem = null
                    stem ?: run {
                        emit(GuideProgress(0, "Couldn't separate the vocal", error = failure ?: "no stem"))
                        return@flow
                    }
                }
                val file = stem!!
                Uri.fromFile(file).toString() to AudioFileFormat.WAV
            }
        }

        emit(GuideProgress(80, "Reading the melody…"))
        val guide = try {
            extract(source.first, source.second)
        } catch (e: Exception) {
            emit(GuideProgress(0, "Couldn't read the vocal stem", error = e.message ?: e.javaClass.simpleName))
            return@flow
        }
        runCatching { cacheFile(track.id).writeText(guide.encode()) }
        emit(GuideProgress(100, "Melody ready: ${guide.notes.size} notes", guide))
    }.flowOn(Dispatchers.Default)

    private fun extract(uri: String, format: AudioFileFormat): MelodyGuide {
        val decoder = AudioDecoders.create(format, context)
        try {
            val pcm = decoder.open(uri)
            val channels = pcm.channels.coerceAtLeast(1)
            val bits = pcm.bitDepth.coerceAtLeast(16)
            val extractor = MelodyExtractor(pcm.sampleRateHz)
            val bytes = ByteArray(8192 * channels * (bits / 8))
            while (true) {
                val n = decoder.read(bytes)
                if (n <= 0) break
                val samples = PcmCodec.toFloat(bytes, n, bits)
                val frames = samples.size / channels
                val mono = FloatArray(frames) { f ->
                    var s = 0f
                    for (c in 0 until channels) s += samples[f * channels + c]
                    s / channels
                }
                extractor.feed(mono)
            }
            return extractor.finish()
        } finally {
            decoder.close()
        }
    }
}
