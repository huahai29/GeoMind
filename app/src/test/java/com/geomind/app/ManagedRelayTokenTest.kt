package com.geomind.app

import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.service.CloudRelayQuotaException
import com.geomind.app.service.ManagedRelayToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

class ManagedRelayTokenTest {
    @Test
    fun enablingAcceptsAResponseAfterFourSecondsWithoutChangingRenewalTimeout() {
        MockWebServer().use { server ->
            val slow = { tokenResponse('a').setHeadersDelay(5, TimeUnit.SECONDS) }
            server.enqueue(slow())
            server.enqueue(slow())
            val client = DeepSeekL2Parser.defaultHttpClient(timeoutSeconds = 4)
            val auth = ManagedRelayToken(server.url("/chat/completions"), client) { 0L }

            assertEquals("a".repeat(64), auth.get(timeoutSeconds = 8))
            assertEquals("a".repeat(64), runBlocking { auth.awaitToken() })
            assertEquals(1, server.requestCount)

            auth.invalidate("Bearer " + "a".repeat(64))
            assertThrows(InterruptedIOException::class.java) { runBlocking { auth.awaitToken() } }
            assertEquals(2, server.requestCount)
        }
    }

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
            val parser = DeepSeekL2Parser(DeepSeekConfig("", endpointUrl = endpoint.toString()), accessToken = auth::awaitToken)
            assertThrows(IOException::class.java) {
                runBlocking { parser.parse("调课通知", "QQ", null, emptyList(), allowRequest = { false }) }
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun cancellingEnrollmentStopsTheCallAndAllowsRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(tokenResponse('b'))
            val client = OkHttpClient()
            val auth = ManagedRelayToken(server.url("/chat"), client) { 0L }
            val job = launch(Dispatchers.IO) { auth.awaitToken() }
            assertEquals("/v1/device-token", server.takeRequest(3, TimeUnit.SECONDS)?.path)
            val enrollment = client.dispatcher.runningCalls().single()
            job.cancelAndJoin()
            assertEquals(true, enrollment.isCanceled())
            assertEquals("b".repeat(64), auth.awaitToken())
        }
    }

    private fun tokenResponse(digit: Char) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"token":"${digit.toString().repeat(64)}","expires_in":1800}""")
}
