package com.windstrom5.rebit.desktop.karaoke

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.windstrom5.rebit.desktop.audio.DesktopDecoders
import com.windstrom5.rebit.desktop.library.Track
import com.windstrom5.rebit.desktop.settings.AppDirs
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.karaoke.MelodyExtractor
import com.windstrom5.rebit.karaoke.MelodyGuide
import com.windstrom5.rebit.playback.dsp.PcmCodec
import com.windstrom5.rebit.playback.dsp.SincResampler
import com.windstrom5.rebit.separation.SpleeterStems
import com.windstrom5.rebit.separation.StemSeparator
import com.windstrom5.rebit.separation.UnetRunner
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.security.MessageDigest

/** A song's separated stems and melody, all at 44.1 kHz, 24-bit WAV. */
class SongStems(val dir: File) {
    fun stem(name: String) = File(dir, "$name.wav")
    val instrumental get() = File(dir, "instrumental.wav")
    val melody: MelodyGuide? get() = File(dir, "melody.txt").takeIf { it.isFile }?.let { MelodyGuide.decode(it.readText()) }
    val complete get() = File(dir, "done").isFile
}

/**
 * Separates songs into vocals / drums / bass / other with the bundled 4-stem Spleeter
 * U-Net (ONNX Runtime) and caches the result under %LOCALAPPDATA%\Re-Bit\stems, keyed by
 * the file's path, size and date. Also writes the ready-mixed instrumental (drums + bass +
 * other) for karaoke and the melody guide from the vocal.
 */
object StemCache {
    private val root get() = File(AppDirs.cache, "stems").apply { mkdirs() }

    fun forTrack(track: Track): SongStems {
        val f = File(track.path)
        val key = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return SongStems(File(root, hash.take(20)))
    }

    /** Separates [track] (skipped when already cached). [progress] gets 0..1. */
    fun separate(track: Track, progress: (Float) -> Unit): SongStems {
        val song = forTrack(track)
        if (song.complete) return song.also { progress(1f) }
        song.dir.mkdirs()

        val names = SpleeterStems.FOUR
        val writers = (names + "instrumental").associateWith { WavWriter(song.stem(it)) }
        val melody = MelodyExtractor(StemSeparator.SAMPLE_RATE)
        OnnxUnet().use { unet ->
            val separator = StemSeparator(unet, names.size) { stems ->
                names.forEachIndexed { i, n -> writers.getValue(n).write(stems[i]) }
                val inst = FloatArray(stems[0].size) { k -> stems[1][k] + stems[2][k] + stems[3][k] }
                writers.getValue("instrumental").write(inst)
                val vocals = stems[0]
                melody.feed(FloatArray(vocals.size / 2) { k -> (vocals[2 * k] + vocals[2 * k + 1]) / 2 })
            }
            decodeStereo44k(track, progress) { separator.feed(it) }
            separator.finish()
        }
        writers.values.forEach { it.close() }
        File(song.dir, "melody.txt").writeText(melody.finish().encode())
        File(song.dir, "done").writeText("1")
        progress(1f)
        return song
    }

    /** Decodes any library format to interleaved stereo float at 44.1 kHz. */
    private fun decodeStereo44k(track: Track, progress: (Float) -> Unit, sink: (FloatArray) -> Unit) {
        val file = File(track.path)
        val decoder = DesktopDecoders.create(DesktopDecoders.formatOf(file) ?: AudioFileFormat.FLAC)
        try {
            val pcm = decoder.open(track.path)
            val ch = pcm.channels.coerceAtLeast(1)
            val bits = pcm.bitDepth
            val resampler = if (pcm.sampleRateHz != StemSeparator.SAMPLE_RATE) {
                SincResampler(2, pcm.sampleRateHz, StemSeparator.SAMPLE_RATE)
            } else null
            val bytes = ByteArray(16_384 * ch * maxOf(bits / 8, 1))
            val totalFrames = (track.durationMs.coerceAtLeast(1) * pcm.sampleRateHz / 1000).toFloat()
            var done = 0L
            while (true) {
                val n = decoder.read(bytes)
                if (n <= 0) break
                val s = PcmCodec.toFloat(bytes, n, bits)
                val frames = s.size / ch
                val stereo = FloatArray(frames * 2) { i ->
                    val f = i / 2
                    if (ch == 1) s[f] else s[f * ch + (i % 2)]
                }
                sink(resampler?.process(stereo) ?: stereo)
                done += frames
                progress((done / totalFrames).coerceAtMost(0.99f))
            }
            resampler?.flush()?.let(sink)
        } finally {
            decoder.close()
        }
    }

    /** Where the model is: next to the DLL when packaged, desktop/models in a dev run. */
    private fun modelFile(): File {
        val name = "spleeter_4stems_unet.onnx"
        val candidates = listOfNotNull(
            System.getProperty("compose.application.resources.dir")?.let { File(it, name) },
            File("models/$name"),
            File("desktop/models/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("$name not found (looked in ${candidates.joinToString { it.path }})")
    }

    private class OnnxUnet : UnetRunner, AutoCloseable {
        private val env = OrtEnvironment.getEnvironment()
        private val session: OrtSession = env.createSession(modelFile().absolutePath, OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceAtMost(8))
        })
        private val shape = longArrayOf(1, StemSeparator.T.toLong(), StemSeparator.F.toLong(), 2)

        override fun run(mix: FloatArray): List<FloatArray> =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(mix), shape).use { input ->
                session.run(mapOf("mix" to input)).use { out ->
                    SpleeterStems.FOUR.map { name ->
                        val t = out.get(name).get() as OnnxTensor
                        FloatArray(mix.size).also { t.floatBuffer.get(it) }
                    }
                }
            }

        override fun close() = session.close()
    }

    /** 24-bit stereo 44.1 kHz WAV, header patched on close. */
    private class WavWriter(file: File) {
        private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
        private var dataBytes = 0L

        fun write(interleaved: FloatArray) {
            val out = ByteArray(interleaved.size * 3)
            for (i in interleaved.indices) {
                val v = Math.round(softClip(interleaved[i]) * 8_388_607f)
                out[3 * i] = v.toByte()
                out[3 * i + 1] = (v shr 8).toByte()
                out[3 * i + 2] = (v shr 16).toByte()
            }
            raf.write(out)
            dataBytes += out.size
        }

        /**
         * A stem (or drums + bass + other) can overshoot full scale where it partly cancelled
         * another stem in the mix; saturate above 0.9 instead of hard-clipping into crackle.
         */
        private fun softClip(x: Float): Float {
            val a = kotlin.math.abs(x)
            if (a <= 0.9f) return x
            return kotlin.math.sign(x) * (0.9f + 0.1f * kotlin.math.tanh((a - 0.9f) / 0.1f))
        }

        fun close() {
            val rate = StemSeparator.SAMPLE_RATE
            val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate)
                .putInt(rate * 2 * 3).putShort(6).putShort(24)
            h.put("data".toByteArray()).putInt(dataBytes.toInt())
            raf.seek(0)
            raf.write(h.array())
            raf.close()
        }
    }
}
