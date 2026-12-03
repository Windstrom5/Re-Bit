package com.windstrom5.rebit.desktop.audio

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * JNI bindings to rebit_audio.dll (desktop-audio/src/jni_bridge.cpp). Errors come back as
 * IllegalStateException with the native message; messages starting "FORMAT:", "NO_DSD:" or
 * "SHARED_RATE:" are expected refusals the player falls back from.
 */
object NativeAudio {

    @Volatile var loadError: String? = null
        private set

    val available: Boolean by lazy {
        try {
            System.load(locateDll().absolutePath)
            true
        } catch (t: Throwable) {
            loadError = t.message ?: t.toString()
            false
        }
    }

    /** Packaged app: Compose's resources dir. Dev run: the native build folder. */
    private fun locateDll(): File {
        val candidates = listOfNotNull(
            System.getProperty("rebit.native.dir")?.let { File(it, DLL) },
            System.getProperty("compose.application.resources.dir")?.let { File(it, DLL) },
            File("../desktop-audio/build/$DLL"),
            File("desktop-audio/build/$DLL"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw UnsatisfiedLinkError("$DLL not found (looked in ${candidates.joinToString { it.path }})")
    }

    private const val DLL = "rebit_audio.dll"

    @JvmStatic external fun listDevices(): String
    @JvmStatic external fun openWasapi(id: String, exclusive: Boolean, rate: Int, bits: Int, channels: Int, bufferMs: Int): Long
    @JvmStatic external fun openAsio(driver: String, rate: Int, bits: Int, channels: Int, dsd: Boolean): Long
    @JvmStatic external fun asioControlPanel(driver: String)
    @JvmStatic external fun describe(handle: Long): String
    @JvmStatic external fun start(handle: Long)
    @JvmStatic external fun stop(handle: Long)
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun abortWrites(handle: Long)
    @JvmStatic external fun setPaused(handle: Long, paused: Boolean)
    @JvmStatic external fun flush(handle: Long)
    @JvmStatic external fun write(handle: Long, data: ByteArray, off: Int, len: Int): Int
    @JvmStatic external fun drain(handle: Long, timeoutMs: Int): Boolean
    /** [framesPlayed, underruns, bufferedFrames, resetRequested] */
    @JvmStatic external fun stats(handle: Long): LongArray

    @JvmStatic external fun decOpen(path: String): Long
    /** [rate, bits, channels, durationMs, lossless] */
    @JvmStatic external fun decFormat(handle: Long): LongArray
    @JvmStatic external fun decRead(handle: Long, buf: ByteArray, off: Int, len: Int): Int
    @JvmStatic external fun decSeek(handle: Long, ms: Long)
    @JvmStatic external fun decClose(handle: Long)
    @JvmStatic external fun readTags(path: String): String

    @JvmStatic external fun dpapi(data: ByteArray, protect: Boolean): ByteArray
}

/**
 * The one thread that opens, starts, stops and closes outputs and lists devices. ASIO drivers
 * are COM objects that expect every call from the thread that loaded them (an STA), so all
 * of that is funnelled here; only write/drain/stats run on the playback thread.
 */
object AudioControl {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "rebit-audio-control").apply { isDaemon = true } }

    fun <T> call(block: () -> T): T = try {
        executor.submit(Callable(block)).get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}
