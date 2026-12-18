package com.geomind.app

import com.geomind.app.engine.*
import com.geomind.app.service.*
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CaptureGuardTest {
    @Test fun explicitRetryDoesNotWaitForAutomaticCooldown() {
        val throttle = RebindThrottle()
        assertTrue(throttle.request(0,true,false))
        assertTrue(throttle.request(5,true,false,true))
        assertFalse(throttle.request(6,true,false,true))
        assertFalse(throttle.request(2006,false,false,true))
        assertFalse(throttle.request(2006,true,true,true))
        assertTrue(throttle.request(2006,true,false,true))
    }
    private val qq = "com.tencent.mobileqq"
    private val config = NotificationWhitelistConfig(enabledAppIds = setOf("qq","wechat","dingtalk"))
    private val allowed = config.withAppConversations("qq", setOf(FollowedConversation("班会群", ConversationMatch.EXACT, "fixture-allow")))
    private val ticket = CaptureTicket(1L, qq, "fixture-allow")

    @Test fun unauthorizedAndSummaryNeverReadOrDispatch() {
        val guard = CaptureGuard()
        guard.diagnostics(true)
        var reads = 0
        var sends = 0
        var discovered = 0
        fun receive(pkg: String, title: String, summary: Boolean = false) {
            guard.read(CaptureMetadata(pkg,summary), title, allowed, { discovered++ }, if (title == "班会群") "fixture-allow" else "fixture-block") { ++reads }?.let { sends++ }
        }
        for (pkg in listOf(qq, "com.tencent.mm", "com.alibaba.android.rimet")) receive(pkg,"私人会话")
        assertEquals(3, discovered)
        receive(qq, "班会群", true)
        assertEquals(3, discovered)
        assertEquals(0, reads)
        assertEquals(0, sends)
        assertFalse(guard.counts.value.records.toString().contains("私人会话"))
        receive(qq, "班会群")
        with(guard.counts.value) {
            assertEquals(3, blocked)
            assertEquals(1, summaries)
            assertEquals(1, authorized)
            assertEquals(0, unauthorizedReads)
            assertEquals(0, unauthorizedSends)
        }
        guard.observeRead(false)
        guard.observeSend(false)
        assertEquals(1, guard.counts.value.unauthorizedReads)
        assertEquals(1, guard.counts.value.unauthorizedSends)
    }

    @Test fun queuedAndReauthorizedCapturesStayExpired() {
        assertTrue(ticket.valid(1,true,allowed,true))
        assertFalse(ticket.valid(1,true,config,true))
        assertFalse(ticket.valid(1,false,allowed,true))
        assertFalse(ticket.valid(1,true,allowed,false))
        assertFalse(ticket.valid(3,true,allowed,true))
    }

    @Test fun revokeDuringTokenWaitSendsNothing() = runBlocking {
        MockWebServer().use { server ->
            var epoch = 1L
            val parser = DeepSeekL2Parser(DeepSeekConfig("", endpointUrl = server.url("/").toString()),
                accessToken = { epoch++; "test" })
            val result = HybridTaskParseRouter(l2Parser = parser).parse("迎新志愿者周末领取服务证", "QQ", null,
                emptyList(), emptyList()) { ticket.valid(epoch,true,allowed,true) }
            assertEquals(0,server.requestCount)
            assertTrue(result.proposals.isEmpty())
        }
    }

    @Test fun revokeAfterConnectionBeforeWritingBodySendsNothing() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val generation = java.util.concurrent.atomic.AtomicLong(1)
            val audit = CaptureGuard()
            val client = DeepSeekL2Parser.defaultHttpClient().newBuilder().addNetworkInterceptor { chain ->
                generation.incrementAndGet()
                chain.proceed(chain.request())
            }.build()
            val parser = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/").toString()), client = client)
            val result = HybridTaskParseRouter(l2Parser = parser).parse("迎新志愿者周末领取服务证","QQ",null,
                emptyList(),emptyList(),allowCloud = CloudPermission({
                    ticket.valid(generation.get(),true,allowed,true)
                }) { audit.observeSend(true) })
            assertEquals(2L, generation.get())
            assertEquals(0, server.requestCount)
            assertEquals(0, audit.counts.value.sends)
            assertTrue(result.proposals.isEmpty())
        }
    }

    @Test fun revokeInFlightCancelsTransportAndNoResultIsPublished() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val observed = AtomicReference<Call>()
            val client = DeepSeekL2Parser.defaultHttpClient().newBuilder().eventListener(object : EventListener() {
                override fun callStart(call: Call) { observed.set(call) }
            }).build()
            val parser = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/").toString()), client = client)
            val audit = CaptureGuard()
            var published = false
            val job = launch(Dispatchers.IO) {
                parser.parse("测试排队通知","QQ",null,emptyList(),CloudPermission({ true }) { audit.observeSend(true) })
                published = true
            }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(observed.get().isCanceled())
            assertEquals(1, audit.counts.value.sends)
            assertFalse(published)
        }
    }

    @Test fun rebindHasCooldownAndRequiresPermission() {
        val throttle = RebindThrottle()
        assertFalse(throttle.request(0,false,false))
        assertFalse(throttle.request(0,true,true))
        assertTrue(throttle.request(0,true,false))
        assertFalse(throttle.request(29_999,true,false))
        assertTrue(throttle.request(30_000,true,false))
    }
}
