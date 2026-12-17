package com.geomind.app.service

import android.os.SystemClock
import com.geomind.app.engine.awaitBoundedBody
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class ManagedRelayToken(
    relay: HttpUrl,
    private val client: OkHttpClient,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime
) {
    private val tokenUrl = relay.newBuilder().encodedPath("/v1/device-token").build()
    private var cached: Token? = null
    private val refresh = Mutex()

    fun get(timeoutSeconds: Long? = null): String = runBlocking {
        val requestClient = if (timeoutSeconds == null) client else client.newBuilder()
            .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .build()
        awaitToken(requestClient)
    }

    suspend fun awaitToken(): String = awaitToken(client)

    private suspend fun awaitToken(requestClient: OkHttpClient): String = refresh.withLock {
        val startedAt = elapsedMillis()
        synchronized(this) { cached }?.takeIf { startedAt < it.refreshAt }?.let { return@withLock it.value }

        val request = Request.Builder().url(tokenUrl).post(ByteArray(0).toRequestBody()).build()
        val body = requestClient.newCall(request).awaitBoundedBody(MAX_TOKEN_RESPONSE_BYTES) { code ->
            if (code == 429) CloudRelayQuotaException() else IOException("Relay enrollment failed ($code)")
        }
        val payload = JSONObject(body)
        val token = payload.optString("token")
        val expiresIn = payload.optLong("expires_in")
        if (!TOKEN_PATTERN.matches(token) || expiresIn !in 60L..3600L) {
            throw IOException("Invalid relay access token")
        }
        synchronized(this) { cached = Token(token, startedAt + (expiresIn - 30) * 1_000) }
        token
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
