package com.geomind.app.service

import android.os.SystemClock
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

internal class ManagedRelayToken(
    relay: HttpUrl,
    private val client: OkHttpClient,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime
) {
    private val tokenUrl = relay.newBuilder().encodedPath("/v1/device-token").build()
    private var cached: Token? = null

    @Synchronized
    fun get(): String {
        val startedAt = elapsedMillis()
        cached?.takeIf { startedAt < it.refreshAt }?.let { return it.value }

        val request = Request.Builder().url(tokenUrl).post(ByteArray(0).toRequestBody()).build()
        return client.newCall(request).execute().use { response ->
            if (response.code == 429) throw CloudRelayQuotaException()
            if (!response.isSuccessful) throw IOException("Relay enrollment failed (${response.code})")
            val body = response.peekBody(MAX_TOKEN_RESPONSE_BYTES + 1)
            if (body.contentLength() > MAX_TOKEN_RESPONSE_BYTES) throw IOException("Relay response too large")
            val payload = JSONObject(body.string())
            val token = payload.optString("token")
            val expiresIn = payload.optLong("expires_in")
            if (!TOKEN_PATTERN.matches(token) || expiresIn !in 60L..3600L) {
                throw IOException("Invalid relay access token")
            }
            cached = Token(token, startedAt + (expiresIn - 30) * 1_000)
            token
        }
    }

    @Synchronized
    fun invalidate(authorization: String?) {
        val token = cached ?: return
        if (authorization == "Bearer ${token.value}") cached = null
    }

    fun cancel() = client.dispatcher.cancelAll()

    private data class Token(val value: String, val refreshAt: Long)

    private companion object {
        const val MAX_TOKEN_RESPONSE_BYTES = 4_096L
        val TOKEN_PATTERN = Regex("^[a-f0-9]{64}$")
    }
}

internal class CloudRelayQuotaException : IOException()
