package com.windstrom5.rebit.desktop.audio

import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.domain.model.PcmFormat
import com.windstrom5.rebit.playback.AiffDecoder
import com.windstrom5.rebit.playback.AudioDecoder
import com.windstrom5.rebit.playback.DsdDecoder
import com.windstrom5.rebit.playback.SourceOpener
import com.windstrom5.rebit.playback.WavDecoder
import java.io.File
import java.io.FileInputStream

/** Plain file paths (and file:// URIs) for the shared decoders. */
object FileSourceOpener : SourceOpener {
    override fun open(uri: String) = toFile(uri).takeIf { it.isFile }?.let(::FileInputStream)

    fun toFile(uri: String): File = if (uri.startsWith("file:")) File(java.net.URI(uri)) else File(uri)
}

/**
 * Media Foundation decoder (FLAC, ALAC, MP3, AAC, WAV through Windows' own codecs). Lossless
 * sources come out at their own bit depth, bit-exact.
 */
class MfDecoder : AudioDecoder {
    private var handle = 0L
    var durationMs = 0L
        private set
    var lossless = false
        private set

    override fun open(uriString: String): PcmFormat {
        close()
        handle = NativeAudio.decOpen(FileSourceOpener.toFile(uriString).absolutePath)
        val f = NativeAudio.decFormat(handle)
        durationMs = f[3]
        lossless = f[4] == 1L
        return PcmFormat(f[0].toInt(), f[1].toInt(), f[2].toInt())
    }

    override fun read(buffer: ByteArray): Int = if (handle == 0L) -1 else NativeAudio.decRead(handle, buffer, 0, buffer.size)

    override fun seek(positionMs: Long) {
        if (handle != 0L) NativeAudio.decSeek(handle, positionMs)
    }

    override fun close() {
        if (handle != 0L) {
            NativeAudio.decClose(handle)
            handle = 0L
        }
    }
}

object DesktopDecoders {

    val EXTENSIONS = setOf("flac", "wav", "wave", "aif", "aiff", "aifc", "dsf", "dff", "m4a", "alac", "mp3", "aac", "mp4")

    fun formatOf(file: File): AudioFileFormat? = when (file.extension.lowercase()) {
        "flac" -> AudioFileFormat.FLAC
        "wav", "wave" -> AudioFileFormat.WAV
        "aif", "aiff", "aifc" -> AudioFileFormat.AIFF
        "dsf" -> AudioFileFormat.DSF
        "dff" -> AudioFileFormat.DFF
        "m4a", "mp4", "alac" -> AudioFileFormat.ALAC
        "aac" -> AudioFileFormat.AAC
        "mp3" -> AudioFileFormat.MP3
        else -> null
    }

    /**
     * WAV / AIFF / DSD go through Re:Bit's own readers (the same code as on Android, so the
     * bytes are the file's bytes); the compressed formats through Media Foundation.
     */
    fun create(format: AudioFileFormat, dsdOutput: DsdDecoder.Output = DsdDecoder.Output.PCM): AudioDecoder = when (format) {
        AudioFileFormat.WAV -> WavDecoder(FileSourceOpener)
        AudioFileFormat.AIFF -> AiffDecoder(FileSourceOpener)
        AudioFileFormat.DSF, AudioFileFormat.DFF -> DsdDecoder(FileSourceOpener, dsdOutput)
        else -> MfDecoder()
    }
}
