package com.geomind.app

import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.service.CloudRelayQuotaException
import com.geomind.app.service.ManagedRelayToken
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ManagedRelayTokenTest {
    @Test
    fun tokenIsObtainedWithoutSendingNotificationDataAndRenewedBeforeExpiry() {
        MockWebServer().use { server ->
            server.enqueue(tokenResponse('a'))
            server.enqueue(tokenResponse('b'))
            var now = 1_000L
            val auth = ManagedRelayToken(server.url("/chat/completions"), OkHttpClient()) { now }
            assertEquals("a".repeat(64), auth.get())
            assertEquals("a".repeat(64), auth.get())
            val enrollment = server.takeRequest()
            assertEquals("POST", enrollment.method)
            assertEquals("/v1/device-token", enrollment.path)
            assertEquals(0L, enrollment.bodySize)
            assertEquals(null, enrollment.getHeader("Authorization"))
            assertEquals(1, server.requestCount)

            now += 1_770_000L
            assertEquals("b".repeat(64), auth.get())
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun rateLimitDoesNotCacheAnInvalidCredential() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(tokenResponse('a'))
            server.enqueue(tokenResponse('b'))
            val auth = ManagedRelayToken(server.url("/chat/completions"), OkHttpClient()) { 0L }
            assertThrows(CloudRelayQuotaException::class.java) { auth.get() }
            assertEquals("a".repeat(64), auth.get())
            auth.invalidate("Bearer ${"a".repeat(64)}")
            assertEquals("b".repeat(64), auth.get())
        }
    }

    @Test
    fun refusingCloudUseDoesNotRequestAToken() {
        MockWebServer().use { server ->
            val endpoint = server.url("/chat/completions")
            val auth = ManagedRelayToken(endpoint, OkHttpClient()) { 0L }
            val parser = DeepSeekL2Parser(DeepSeekConfig("", endpointUrl = endpoint.toString()), accessToken = auth::get)
            assertThrows(IOException::class.java) {
                runBlocking { parser.parse("调课通知", "QQ", null, emptyList(), allowRequest = { false }) }
            }
            assertEquals(0, server.requestCount)
        }
    }

    private fun tokenResponse(digit: Char) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"token":"${digit.toString().repeat(64)}","expires_in":1800}""")
}
