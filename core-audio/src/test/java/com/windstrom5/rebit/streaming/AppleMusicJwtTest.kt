package com.windstrom5.rebit.streaming

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class AppleMusicJwtTest {

    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val p8 = "-----BEGIN PRIVATE KEY-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded) +
        "\n-----END PRIVATE KEY-----"

    @Test
    fun `token has Apple's header and claims and a signature the public key verifies`() {
        val key = AppleMusicJwt.parsePrivateKey(p8)
        val token = AppleMusicJwt.sign("TEAM123456", "KEY1234567", key, 1_000, 44_200)
        val (h, p, s) = token.split(".")
        val dec = Base64.getUrlDecoder()
        val header = JSONObject(String(dec.decode(h)))
        val payload = JSONObject(String(dec.decode(p)))
        assertEquals("ES256", header.getString("alg"))
        assertEquals("KEY1234567", header.getString("kid"))
        assertEquals("TEAM123456", payload.getString("iss"))
        assertEquals(1_000L, payload.getLong("iat"))
        assertEquals(44_200L, payload.getLong("exp"))

        val raw = dec.decode(s)
        assertEquals(64, raw.size)
        val ok = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initVerify(pair.public)
            update("$h.$p".toByteArray())
            verify(raw)
        }
        assertTrue(ok)
    }

    @Test
    fun `many signatures all convert to 64 bytes and verify`() {
        val key = AppleMusicJwt.parsePrivateKey(p8)
        repeat(200) { n ->
            val token = AppleMusicJwt.sign("T", "K", key, n.toLong(), n + 60L)
            val parts = token.split(".")
            val raw = Base64.getUrlDecoder().decode(parts[2])
            val ok = Signature.getInstance("SHA256withECDSAinP1363Format").run {
                initVerify(pair.public)
                update("${parts[0]}.${parts[1]}".toByteArray())
                verify(raw)
            }
            assertTrue("signature $n", ok)
        }
    }

    @Test
    fun `a key pasted into a one-line field still parses`() {
        val oneLine = p8.replace("\n", "")
        assertEquals(AppleMusicJwt.parsePrivateKey(p8), AppleMusicJwt.parsePrivateKey(oneLine))
    }

    @Test
    fun `garbage instead of a p8 key is refused with a readable message`() {
        assertThrows(IllegalArgumentException::class.java) { AppleMusicJwt.parsePrivateKey("") }
        assertThrows(IllegalArgumentException::class.java) { AppleMusicJwt.parsePrivateKey("not a key!!") }
        assertThrows(IllegalArgumentException::class.java) {
            AppleMusicJwt.parsePrivateKey("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----")
        }
    }

    @Test
    fun `apple music tracks say where they play`() {
        val t = StreamTrack(StreamingProvider.APPLE_MUSIC, "1", "Song", "Artist", null, 1000, null, 0, 0, externalUrl = "https://music.apple.com/x")
        assertEquals("Plays in Apple Music", t.qualityLabel)
        assertEquals(false, StreamingProvider.APPLE_MUSIC.bitPerfectCapable)
        assertEquals(StreamingProvider.APPLE_MUSIC, StreamingProvider.fromId("applemusic"))
    }
}
