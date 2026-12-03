package com.windstrom5.rebit.streaming

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Where a platform keeps session tokens and the developer keys the listener typed in:
 * the Android Keystore on mobile, a DPAPI-protected file on Windows. Passwords are never
 * stored, only used once to obtain a session token.
 */
interface StreamingCredentialStore {
    fun put(name: String, value: String)
    fun get(name: String): String?
    fun remove(vararg names: String)
}

/** Error from a streaming service, with the provider's own message where it gave one. */
class StreamingException(
    message: String,
    val httpCode: Int = -1,
    val errorCode: String? = null
) : Exception(message)

object StreamingHttp {
    /** Set once at start-up by each app ("Re:Bit/1.0 (Android)", "Re:Bit/1.0 (Windows)"). */
    @Volatile var userAgent = "Re:Bit/1.0"

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun query(vararg params: Pair<String, String>): String =
        params.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

    /** One JSON round-trip. Empty bodies (204) come back as an empty object. */
    suspend fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
        jsonBody: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val body: Pair<String, String>? = when {
                form != null -> query(*form.entries.map { it.key to it.value }.toTypedArray()) to
                    "application/x-www-form-urlencoded"
                jsonBody != null -> jsonBody to "application/json"
                else -> null
            }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", body.second)
                conn.outputStream.use { it.write(body.first.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val parsed = runCatching { JSONObject(text) }.getOrNull()
                throw StreamingException(
                    message = parsed?.let(::describeError) ?: "HTTP $code",
                    httpCode = code,
                    errorCode = parsed?.optString("error")?.takeIf { it.isNotEmpty() }
                )
            }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun describeError(j: JSONObject): String {
        j.optString("error_description").takeIf { it.isNotEmpty() }?.let { return it }
        j.optString("userMessage").takeIf { it.isNotEmpty() }?.let { return it }
        j.optString("message").takeIf { it.isNotEmpty() }?.let { return it }
        j.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }?.let { return it }
        j.optString("error").takeIf { it.isNotEmpty() }?.let { return it }
        return "Request failed"
    }
}

/** `optString` that returns null instead of "" for missing/null keys. */
fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
