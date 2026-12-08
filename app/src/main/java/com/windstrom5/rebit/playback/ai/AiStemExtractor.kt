package com.windstrom5.rebit.playback.ai

import com.windstrom5.rebit.playback.AudioDecoders
import android.content.Context
import android.util.Log
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.domain.model.AudioTrackModel
import com.windstrom5.rebit.domain.model.KaraokeModeType
import com.windstrom5.rebit.domain.repository.AudioLibraryRepository
import com.windstrom5.rebit.playback.FlacDecoder
import com.windstrom5.rebit.playback.WavDecoder
import kotlinx.coroutines.Dispatchers
import com.windstrom5.rebit.playback.dsp.PcmCodec
import com.windstrom5.rebit.playback.dsp.SincResampler
import com.windstrom5.rebit.separation.StemSeparator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

data class StemExtractionProgress(
    val progressPercent: Int = 0,
    val statusMessage: String = "",
    val isCompleted: Boolean = false,
    val outputFile: File? = null,
    val error: String? = null
)

/**
 * On-device stem extractor. Two tiers, chosen automatically per track:
 *  - Neural (Full edition): [SpleeterNeuralSeparator], Deezer's 4-stem model on the GPU,
 *    NNAPI or CPU. One pass writes every stem (acapella, drums, bass, other, instrumental),
 *    so switching between them afterwards is instant. Any sample rate and mono work: the
 *    audio is resampled to the model's 44.1 kHz and back.
 *  - DSP fallback (Lite, or the model failing to load): [AiVocalIsolator] in a batch pass,
 *    instrumental / acapella only.
 */
class AiStemExtractor(
    private val context: Context? = null,
    private val audioLibraryRepository: AudioLibraryRepository
) {

    private val vocalIsolator = AiVocalIsolator(context)
    private val neuralSeparator = context?.let { SpleeterNeuralSeparator(it) }

    /**
     * Extracts an instrumental or acapella stem from the given track directly on the device.
     */
    fun extractStem(
        track: AudioTrackModel,
        mode: KaraokeModeType = KaraokeModeType.INSTRUMENTAL_ONLY,
        strength: Float = 0.95f
    ): Flow<StemExtractionProgress> = flow {
        val ctx = context
        if (ctx == null) {
            emit(StemExtractionProgress(0, "Android context required for decoding", isCompleted = true, error = "Context is null"))
            return@flow
        }

        val decoder = AudioDecoders.create(track.format, ctx)

        val pcmFormat = try {
            decoder.open(track.filePath)
        } catch (e: Exception) {
            emit(StemExtractionProgress(0, "Failed to open track: ${e.message}", isCompleted = true, error = e.message))
            return@flow
        }

        val sampleRate = pcmFormat.sampleRateHz
        val channels = pcmFormat.channels
        val bitDepth = pcmFormat.bitDepth

        val useNeural = neuralSeparator?.available == true
        if (useNeural) {
            separateAllStems(ctx, track, mode, decoder, sampleRate, channels, bitDepth)
            return@flow
        }
        if (mode.needsStem) {
            decoder.close()
            emit(StemExtractionProgress(0, "Drums, bass and other need the Full edition's 4-stem model", isCompleted = true, error = "4-stem model not in this edition"))
            return@flow
        }
        emit(
            StemExtractionProgress(0, "Initializing on-device stem extractor...")
        )

        // Prepare app cache directory (kept in private cache, not in music folder)
        val outputDir = File(ctx.externalCacheDir ?: ctx.cacheDir, "stem_cache").apply {
            if (!exists()) mkdirs()
        }
        val outputFile = File(outputDir, "stem_${track.id}_${mode.stem}.wav")
        val tempFile = File(outputDir, "stem_${track.id}_${mode.stem}.tmp")

        emit(StemExtractionProgress(5, "Rendering to high-speed audio cache..."))

        var totalBytesWritten = 0L
        val fos = try {
            FileOutputStream(tempFile)
        } catch (e: Exception) {
            decoder.close()
            emit(StemExtractionProgress(0, "Failed to create cache file: ${e.message}", isCompleted = true, error = e.message))
            return@flow
        }
        writeWavHeaderPlaceholder(fos)

        // The DSP separator delays its output by its FFT length. For the stem to line up with
        // the original (lyrics, seeking, A-B loops) that many leading output samples are
        // dropped here, and the tail is recovered with flush() at the end.
        vocalIsolator.reset()
        var skipFloats = vocalIsolator.latencyFrames(sampleRate) * 2

        fun writePcm16(floats: FloatArray) {
            val from = minOf(skipFloats, floats.size)
            skipFloats -= from
            val count = floats.size - from
            if (count <= 0) return
            val outBytes = ByteArray(count * 2)
            for (i in 0 until count) {
                val s = Math.round(floats[from + i] * 32768.0f).coerceIn(-32768, 32767)
                val dst = i * 2
                outBytes[dst] = (s and 0xFF).toByte()
                outBytes[dst + 1] = ((s ushr 8) and 0xFF).toByte()
            }
            fos.write(outBytes)
            totalBytesWritten += outBytes.size
        }

        val bytesPerSample = (bitDepth / 8).coerceAtLeast(2)
        val frameBytes = channels * bytesPerSample
        val bufferSize = 8192 * frameBytes
        val readBuffer = ByteArray(bufferSize)

        val totalFrames = if (track.durationMs > 0) (track.durationMs * sampleRate) / 1000L else 1000000L
        var processedFrames = 0L

        try {
            while (true) {
                val n = decoder.read(readBuffer)
                if (n <= 0) break

                // Convert to float samples
                val sampleCount = n / bytesPerSample
                val floats = FloatArray(sampleCount)
                when (bitDepth) {
                    24 -> {
                        val factor = 1.0f / 8388608.0f
                        for (i in 0 until sampleCount) {
                            val offset = i * 3
                            val b0 = readBuffer[offset].toInt() and 0xFF
                            val b1 = readBuffer[offset + 1].toInt() and 0xFF
                            val b2 = readBuffer[offset + 2].toInt()
                            val sampleInt = (b2 shl 16) or (b1 shl 8) or b0
                            floats[i] = (sampleInt * factor).coerceIn(-1.0f, 1.0f)
                        }
                    }
                    32 -> {
                        val factor = 1.0f / 2147483648.0f
                        for (i in 0 until sampleCount) {
                            val offset = i * 4
                            val b0 = readBuffer[offset].toInt() and 0xFF
                            val b1 = readBuffer[offset + 1].toInt() and 0xFF
                            val b2 = readBuffer[offset + 2].toInt() and 0xFF
                            val b3 = readBuffer[offset + 3].toInt()
                            val sampleInt = (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
                            floats[i] = (sampleInt * factor).coerceIn(-1.0f, 1.0f)
                        }
                    }
                    else -> { // 16-bit
                        val factor = 1.0f / 32768.0f
                        for (i in 0 until sampleCount) {
                            val offset = i * 2
                            val low = readBuffer[offset].toInt() and 0xFF
                            val high = readBuffer[offset + 1].toInt() shl 8
                            val sample = (high or low).toShort()
                            floats[i] = (sample * factor).coerceIn(-1.0f, 1.0f)
                        }
                    }
                }

                vocalIsolator.processFloats(
                    floats = floats,
                    sampleRate = sampleRate,
                    mode = mode,
                    strength = strength,
                    preserveBass = true,
                    keyShiftSemitones = 0
                )
                writePcm16(floats)

                processedFrames += (sampleCount / channels)
                val percent = minOf(95, 5 + ((processedFrames.toFloat() / totalFrames) * 90).toInt())
                emit(StemExtractionProgress(percent, "Extracting stems on-device... $percent%"))
            }

            // Emit the audio still inside the separator so the stem isn't cut short.
            writePcm16(vocalIsolator.flush(sampleRate, mode, strength, true))

            fos.flush()
            fos.close()
            decoder.close()

            // Finalize WAV Header with exact file sizes on temp file
            finalizeWavHeader(tempFile, totalBytesWritten, sampleRate, channels, 16)

            // Atomic rename
            if (outputFile.exists()) {
                outputFile.delete()
            }
            tempFile.renameTo(outputFile)

            emit(
                StemExtractionProgress(
                    progressPercent = 100,
                    statusMessage = "Cached Successfully! (Ready for Instant Playback)",
                    isCompleted = true,
                    outputFile = outputFile
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Stem extraction error: ${e.message}", e)
            try { fos.close() } catch (_: Exception) {}
            try { decoder.close() } catch (_: Exception) {}
            try { if (tempFile.exists()) tempFile.delete() } catch (_: Exception) {}
            emit(StemExtractionProgress(0, "Extraction failed: ${e.message}", isCompleted = true, error = e.message))
        }
    }.flowOn(Dispatchers.IO)

    /** True when drums / bass / other can be made (Full edition with the 4-stem model). */
    val hasFourStems: Boolean get() = neuralSeparator?.available == true

    /**
     * Neural path: separates the whole track once into every stem, each written at the
     * track's own sample rate (16-bit stereo WAV) so it plays exactly like the original.
     */
    private suspend fun FlowCollector<StemExtractionProgress>.separateAllStems(
        ctx: Context, track: AudioTrackModel, mode: KaraokeModeType,
        decoder: com.windstrom5.rebit.playback.AudioDecoder, sampleRate: Int, channels: Int, bitDepth: Int,
    ) {
        val separatorModel = neuralSeparator!!
        val dir = File(ctx.externalCacheDir ?: ctx.cacheDir, "stem_cache").apply { mkdirs() }
        val names = listOf("acapella", "drums", "bass", "other", "instrumental")
        val temps = names.map { File(dir, "stem_${track.id}_$it.tmp") }
        val outs = temps.map { FileOutputStream(it).apply { writeWavHeaderPlaceholder(this) } }
        val written = LongArray(names.size)
        val back = names.map { SincResampler(2, StemSeparator.SAMPLE_RATE, sampleRate) }
        fun put(i: Int, f: FloatArray) {
            val bytes = ByteArray(f.size * 2)
            for (k in f.indices) {
                val v = Math.round(f[k] * 32767f).coerceIn(-32768, 32767)
                bytes[2 * k] = v.toByte()
                bytes[2 * k + 1] = (v shr 8).toByte()
            }
            outs[i].write(bytes)
            written[i] += bytes.size
        }
        fun write(i: Int, stereo44k: FloatArray) = put(i, back[i].process(stereo44k))
        try {
            emit(StemExtractionProgress(1, "Loading the 4-stem model..."))
            val separator = separatorModel.newSeparator { stems ->
                for (s in 0 until 4) write(s, stems[s])
                write(4, FloatArray(stems[0].size) { k -> stems[1][k] + stems[2][k] + stems[3][k] })
            } ?: error("The 4-stem model failed to load")
            val to44k = SincResampler(2, sampleRate, StemSeparator.SAMPLE_RATE)
            val ch = channels.coerceAtLeast(1)
            val buf = ByteArray(16_384 * ch * (bitDepth / 8).coerceAtLeast(1))
            val totalFrames = (track.durationMs.coerceAtLeast(1) * sampleRate / 1000).toFloat()
            var frames = 0L
            var lastPercent = -1
            while (true) {
                val n = decoder.read(buf)
                if (n <= 0) break
                val x = PcmCodec.toFloat(buf, n, bitDepth)
                val fr = x.size / ch
                val stereo = FloatArray(fr * 2) { i -> if (ch == 1) x[i / 2] else x[(i / 2) * ch + (i % 2)] }
                separator.feed(to44k.process(stereo))
                frames += fr
                val percent = minOf(97, 2 + (frames / totalFrames * 95).toInt())
                if (percent != lastPercent) {
                    lastPercent = percent
                    emit(StemExtractionProgress(percent, "Separating 4 stems on ${separatorModel.backendName}... $percent%"))
                }
            }
            separator.feed(to44k.flush())
            separator.finish()
            for (i in names.indices) {
                put(i, back[i].flush())
                outs[i].close()
                finalizeWavHeader(temps[i], written[i], sampleRate, 2, 16)
                val target = File(dir, "stem_${track.id}_${names[i]}.wav")
                target.delete()
                temps[i].renameTo(target)
            }
            emit(StemExtractionProgress(100, "All 4 stems ready (${separatorModel.backendName})", isCompleted = true,
                outputFile = File(dir, "stem_${track.id}_${mode.stem}.wav")))
        } catch (e: Throwable) {
            Log.e(TAG, "4-stem separation failed: ${e.message}", e)
            outs.forEach { runCatching { it.close() } }
            temps.forEach { it.delete() }
            emit(StemExtractionProgress(0, "Separation failed: ${e.message}", isCompleted = true, error = e.message ?: e.toString()))
        } finally {
            runCatching { decoder.close() }
        }
    }

    /**
     * Checks if a stem is already cached for the given track.
     */
    fun getCachedStem(trackId: Long, mode: KaraokeModeType): File? {
        val ctx = context ?: return null
        val outputDir = File(ctx.externalCacheDir ?: ctx.cacheDir, "stem_cache")
        val file = File(outputDir, "stem_${trackId}_${mode.stem}.wav")
        return if (file.exists() && file.length() > 44) file else null
    }

    /**
     * Calculates total bytes consumed by all cached stems.
     */
    fun getCacheSizeBytes(): Long {
        val ctx = context ?: return 0L
        val outputDir = File(ctx.externalCacheDir ?: ctx.cacheDir, "stem_cache")
        if (!outputDir.exists()) return 0L
        return outputDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    /**
     * Deletes all cached stems to free up storage.
     */
    fun clearStemCache(): Boolean {
        val ctx = context ?: return false
        val outputDir = File(ctx.externalCacheDir ?: ctx.cacheDir, "stem_cache")
        if (!outputDir.exists()) return true
        return outputDir.listFiles()?.all { it.delete() } ?: true
    }

    private fun writeWavHeaderPlaceholder(fos: FileOutputStream) {
        val dummy = ByteArray(44)
        fos.write(dummy)
    }

    private fun finalizeWavHeader(file: File, pcmDataLength: Long, sampleRate: Int, channels: Int, bitDepth: Int) {
        val raf = RandomAccessFile(file, "rw")
        val totalDataLen = pcmDataLength + 36
        val byteRate = sampleRate * channels * (bitDepth / 8)

        raf.seek(0)
        raf.writeBytes("RIFF")
        raf.write(intToLittleEndian(totalDataLen.toInt()))
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        raf.write(intToLittleEndian(16)) // Subchunk1Size for PCM
        raf.write(shortToLittleEndian(1)) // AudioFormat 1 = PCM
        raf.write(shortToLittleEndian(channels.toShort()))
        raf.write(intToLittleEndian(sampleRate))
        raf.write(intToLittleEndian(byteRate))
        raf.write(shortToLittleEndian((channels * (bitDepth / 8)).toShort())) // BlockAlign
        raf.write(shortToLittleEndian(bitDepth.toShort()))
        raf.writeBytes("data")
        raf.write(intToLittleEndian(pcmDataLength.toInt()))
        raf.close()
    }

    private fun intToLittleEndian(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun shortToLittleEndian(value: Short): ByteArray = byteArrayOf(
        (value.toInt() and 0xFF).toByte(),
        ((value.toInt() ushr 8) and 0xFF).toByte()
    )

    companion object {
        private const val TAG = "AiStemExtractor"
    }
}
