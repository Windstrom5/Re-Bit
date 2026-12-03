package com.windstrom5.rebit.desktop.streaming

import com.windstrom5.rebit.desktop.audio.NativeAudio
import com.windstrom5.rebit.desktop.settings.AppDirs
import com.windstrom5.rebit.domain.model.PcmFormat
import com.windstrom5.rebit.streaming.AppleMusicClient
import com.windstrom5.rebit.streaming.BufferState
import com.windstrom5.rebit.streaming.QobuzClient
import com.windstrom5.rebit.streaming.ResolvedStream
import com.windstrom5.rebit.streaming.StreamCache
import com.windstrom5.rebit.streaming.StreamSourceResolver
import com.windstrom5.rebit.streaming.StreamTrack
import com.windstrom5.rebit.streaming.StreamingCredentialStore
import com.windstrom5.rebit.streaming.StreamingException
import com.windstrom5.rebit.streaming.StreamingHttp
import com.windstrom5.rebit.streaming.StreamingProvider
import com.windstrom5.rebit.streaming.TidalClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * Streaming tokens and keys, encrypted with Windows DPAPI (tied to the signed-in Windows
 * user, like the Android Keystore on mobile). Passwords are never stored.
 */
class DpapiCredentialStore(private val file: File = File(AppDirs.root, "credentials.json")) : StreamingCredentialStore {
    private val lock = Any()

    private fun load(): JSONObject = try {
        if (file.isFile) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) {
        JSONObject()
    }

    private fun save(o: JSONObject) {
        file.writeText(o.toString())
    }

    override fun put(name: String, value: String) = synchronized(lock) {
        val sealed = NativeAudio.dpapi(value.toByteArray(Charsets.UTF_8), true)
        save(load().put(name, Base64.getEncoder().encodeToString(sealed)))
    }

    override fun get(name: String): String? = synchronized(lock) {
        val stored = load().optString(name).takeIf { it.isNotEmpty() } ?: return null
        try {
            String(NativeAudio.dpapi(Base64.getDecoder().decode(stored), false), Charsets.UTF_8)
        } catch (_: Exception) {
            null // another Windows user's file, or damaged: treat as signed out
        }
    }

    override fun remove(vararg names: String) = synchronized(lock) {
        val o = load()
        names.forEach { o.remove(it) }
        save(o)
    }
}

/**
 * The desktop twin of the Android StreamingManager: Qobuz and Tidal FLAC is downloaded into
 * the cache and played through the bit-perfect path like a local file; Apple Music is search
 * plus hand-off to the Apple Music app.
 */
class DesktopStreaming : StreamSourceResolver {

    private val store = DpapiCredentialStore()
    private val cache = StreamCache(AppDirs.cache)
    private val resolveMutex = Mutex()

    val qobuz = QobuzClient(store)
    val tidal = TidalClient(store)
    val appleMusic = AppleMusicClient(store)

    /** The providers the desktop app offers (Spotify stays mobile-only: it's a remote for its own app). */
    val providers = listOf(StreamingProvider.QOBUZ, StreamingProvider.TIDAL, StreamingProvider.APPLE_MUSIC)

    private val _signedIn = MutableStateFlow(currentSignedIn())
    val signedIn: StateFlow<Set<StreamingProvider>> = _signedIn.asStateFlow()

    private val _buffer = MutableStateFlow<BufferState?>(null)
    val buffer: StateFlow<BufferState?> = _buffer.asStateFlow()

    @Volatile var preferHiRes: Boolean = true

    init {
        StreamingHttp.userAgent = "Re:Bit/1.0 (Windows)"
    }

    fun refreshSessions() {
        _signedIn.value = currentSignedIn()
    }

    fun signOut(provider: StreamingProvider) {
        when (provider) {
            StreamingProvider.QOBUZ -> qobuz.logout()
            StreamingProvider.TIDAL -> tidal.logout()
            StreamingProvider.APPLE_MUSIC -> appleMusic.logout()
            StreamingProvider.SPOTIFY -> Unit
        }
        refreshSessions()
    }

    suspend fun search(provider: StreamingProvider, query: String): List<StreamTrack> = when (provider) {
        StreamingProvider.QOBUZ -> qobuz.search(query)
        StreamingProvider.TIDAL -> tidal.search(query)
        StreamingProvider.APPLE_MUSIC -> appleMusic.search(query)
        StreamingProvider.SPOTIFY -> emptyList()
    }

    /** Downloads (or reuses) the FLAC behind a stream:// path; returns its file path and real format. */
    override suspend fun resolve(streamUri: String): ResolvedStream = resolveMutex.withLock {
        val (provider, remoteId) = StreamSourceResolver.parse(streamUri)
            ?: throw StreamingException("Unrecognised streaming track.")
        val title = "${provider.displayName} track"
        try {
            val (url, pcm) = when (provider) {
                StreamingProvider.QOBUZ -> qobuz.fileUrl(remoteId, preferHiRes).let { it.url to PcmFormat(it.sampleRateHz, it.bitDepth, 2) }
                StreamingProvider.TIDAL -> tidal.fileUrl(remoteId).let { it.url to PcmFormat(it.sampleRateHz, it.bitDepth, 2) }
                StreamingProvider.APPLE_MUSIC, StreamingProvider.SPOTIFY -> throw StreamingException(
                    "${provider.displayName} plays in its own app; Re:Bit can't route its audio."
                )
            }
            val key = "${provider.id}_${remoteId}_${pcm.bitDepth}_${pcm.sampleRateHz}"
            _buffer.value = BufferState(title, 0L, 0L)
            val file = cache.fetch(key, url) { read, total -> _buffer.value = BufferState(title, read, total) }
            cache.trim()
            ResolvedStream(file.absolutePath, pcm)
        } finally {
            _buffer.value = null
        }
    }

    private fun currentSignedIn(): Set<StreamingProvider> = buildSet {
        if (qobuz.isLoggedIn) add(StreamingProvider.QOBUZ)
        if (tidal.isLoggedIn) add(StreamingProvider.TIDAL)
        if (appleMusic.isLoggedIn) add(StreamingProvider.APPLE_MUSIC)
    }
}
