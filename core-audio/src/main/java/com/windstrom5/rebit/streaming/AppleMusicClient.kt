package com.windstrom5.rebit.streaming

import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Apple Music catalogue search for a listener with their own Apple Developer MusicKit key.
 *
 * Apple Music audio is FairPlay-protected, so no third-party player can decode it, let alone
 * route it bit-perfect. Re:Bit only searches the catalogue and hands the chosen song to the
 * Apple Music app (Android, Windows) or the web player, through [StreamTrack.externalUrl].
 *
 * Catalogue requests need a developer token: an ES256 JWT signed with the MusicKit private
 * key (`AuthKey_XXXXXXXXXX.p8`) from developer.apple.com, with its Key ID and Team ID. The
 * key is stored like the other providers' secrets; nothing is bundled with the app.
 */
class AppleMusicClient(private val store: StreamingCredentialStore) {

    val isLoggedIn: Boolean get() = !store.get(K_KEY).isNullOrEmpty()
    val savedTeamId: String get() = store.get(K_TEAM).orEmpty()
    val savedKeyId: String get() = store.get(K_KEY_ID).orEmpty()
    val storefront: String get() = store.get(K_STOREFRONT) ?: "us"

    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedUntilSec = 0L

    /** Checks the key by signing a token and running one real search, then saves it. */
    suspend fun configure(teamId: String, keyId: String, privateKeyP8: String, storefront: String) {
        require(teamId.isNotBlank() && keyId.isNotBlank()) { "Enter your Team ID and Key ID." }
        val key = AppleMusicJwt.parsePrivateKey(privateKeyP8)
        val front = storefront.trim().lowercase().ifEmpty { "us" }
        require(front.matches(Regex("[a-z]{2}"))) { "The storefront is a two-letter country code, like us or id." }
        val now = System.currentTimeMillis() / 1000
        val token = AppleMusicJwt.sign(teamId.trim(), keyId.trim(), key, now, now + TOKEN_LIFETIME_SEC)
        searchWith(token, front, "test", 1)
        store.put(K_TEAM, teamId.trim())
        store.put(K_KEY_ID, keyId.trim())
        store.put(K_KEY, privateKeyP8.trim())
        store.put(K_STOREFRONT, front)
        cachedToken = token
        cachedUntilSec = now + TOKEN_LIFETIME_SEC
    }

    fun logout() {
        store.remove(K_TEAM, K_KEY_ID, K_KEY, K_STOREFRONT)
        cachedToken = null
    }

    suspend fun search(query: String, limit: Int = 25): List<StreamTrack> =
        searchWith(developerToken(), storefront, query, limit)

    private suspend fun searchWith(token: String, front: String, query: String, limit: Int): List<StreamTrack> {
        val json = StreamingHttp.request(
            url = "$API/catalog/$front/search?" + StreamingHttp.query(
                "term" to query, "types" to "songs", "limit" to limit.coerceIn(1, 25).toString()
            ),
            headers = mapOf("Authorization" to "Bearer $token")
        )
        val items = json.optJSONObject("results")?.optJSONObject("songs")?.optJSONArray("data") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            val a = o.optJSONObject("attributes") ?: return@mapNotNull null
            StreamTrack(
                provider = StreamingProvider.APPLE_MUSIC,
                remoteId = o.optStringOrNull("id") ?: return@mapNotNull null,
                title = a.optString("name"),
                artist = a.optStringOrNull("artistName") ?: "Unknown artist",
                album = a.optStringOrNull("albumName"),
                durationMs = a.optLong("durationInMillis"),
                artworkUrl = a.optJSONObject("artwork")?.optStringOrNull("url")
                    ?.replace("{w}", "320")?.replace("{h}", "320"),
                maxSampleRateHz = 0,
                maxBitDepth = 0,
                streamable = a.has("playParams"),
                externalUrl = a.optStringOrNull("url")
            )
        }
    }

    private fun developerToken(): String {
        val now = System.currentTimeMillis() / 1000
        cachedToken?.let { if (now < cachedUntilSec - 300) return it }
        val team = store.get(K_TEAM)
        val keyId = store.get(K_KEY_ID)
        val p8 = store.get(K_KEY)
        if (team.isNullOrEmpty() || keyId.isNullOrEmpty() || p8.isNullOrEmpty()) {
            throw StreamingException("Set up Apple Music first.")
        }
        val token = AppleMusicJwt.sign(team, keyId, AppleMusicJwt.parsePrivateKey(p8), now, now + TOKEN_LIFETIME_SEC)
        cachedToken = token
        cachedUntilSec = now + TOKEN_LIFETIME_SEC
        return token
    }

    private companion object {
        const val API = "https://api.music.apple.com/v1"
        const val TOKEN_LIFETIME_SEC = 12 * 3600L
        const val K_TEAM = "applemusic_team"
        const val K_KEY_ID = "applemusic_key_id"
        const val K_KEY = "applemusic_p8"
        const val K_STOREFRONT = "applemusic_storefront"
    }
}

/** The Apple Music developer token: an ES256-signed JWT. Pure, so it is unit-testable. */
object AppleMusicJwt {

    /** Reads a MusicKit `.p8` file's text (PKCS#8, PEM) as an EC private key. */
    fun parsePrivateKey(p8: String): PrivateKey {
        val body = p8.replace(Regex("-----[A-Z ]+-----"), "").filterNot { it.isWhitespace() }
        if (body.isEmpty()) throw IllegalArgumentException("Paste the whole .p8 key, including the BEGIN/END lines.")
        val der = try {
            Base64.getDecoder().decode(body)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("That isn't a .p8 key (not base64).")
        }
        return try {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
        } catch (e: Exception) {
            throw IllegalArgumentException("That isn't a MusicKit .p8 key.")
        }
    }

    fun sign(teamId: String, keyId: String, key: PrivateKey, issuedAtSec: Long, expiresAtSec: Long): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = """{"alg":"ES256","kid":"${escape(keyId)}","typ":"JWT"}"""
        val payload = """{"iss":"${escape(teamId)}","iat":$issuedAtSec,"exp":$expiresAtSec}"""
        val input = enc.encodeToString(header.toByteArray()) + "." + enc.encodeToString(payload.toByteArray())
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(input.toByteArray(Charsets.US_ASCII))
            sign()
        }
        return input + "." + enc.encodeToString(derToJose(der, 32))
    }

    /** ECDSA signatures come out DER-encoded; JWTs want the raw r ‖ s, each [size] bytes. */
    fun derToJose(der: ByteArray, size: Int): ByteArray {
        var i = 2
        if (der[1].toInt() and 0x80 != 0) i += der[1].toInt() and 0x7F
        fun readInt(): ByteArray {
            require(der[i].toInt() == 0x02) { "bad DER signature" }
            val len = der[i + 1].toInt() and 0xFF
            val v = der.copyOfRange(i + 2, i + 2 + len)
            i += 2 + len
            val trimmed = v.dropWhile { it.toInt() == 0 }.toByteArray()
            require(trimmed.size <= size) { "bad DER signature" }
            return ByteArray(size - trimmed.size) + trimmed
        }
        return readInt() + readInt()
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
