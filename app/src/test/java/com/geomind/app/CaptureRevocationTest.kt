package com.geomind.app

import com.geomind.app.engine.CloudPermission
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.CaptureEpoch
import com.geomind.app.service.CaptureGuard
import com.geomind.app.service.CaptureMetadata
import com.geomind.app.service.CaptureTicket
import com.geomind.app.service.RebindThrottle
import com.geomind.app.service.NotificationListenerReconnect
import com.geomind.app.service.trustedConversationTitle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Synthetic metadata and loopback only; no device, API key or real chat data. */
class CaptureRevocationTest {
    private val qq = "com.tencent.mobileqq"
    private val selected = "项目组"
    private val rule = FollowedConversation(selected, ConversationMatch.EXACT, "fixture-allow")
    private val config = NotificationWhitelistConfig(enabledAppIds = setOf("qq", "wechat", "dingtalk"))

    @Test fun otherDialogAndEmptyRulesNeverReadOrSendForEveryChatPackage() = runBlocking {
        MockWebServer().use { server ->
            val parser = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/").toString()))
            val guard = CaptureGuard()
            guard.diagnostics(true)
            var reads = 0
            for (app in FollowedChatApp.entries) {
                val followed = config.withAppConversations(app.appId, setOf(rule))
                for (pkg in app.packages) {
                    for (snapshot in listOf(config, followed)) {
                        val body = guard.read(CaptureMetadata(pkg, false, title = true), "私人群", snapshot, {}) {
                            reads++
                            "模拟通知"
                        }
                        if (body != null) parser.parse(body, app.label, null, emptyList())
                    }
                    assertEquals("允许", guard.read(CaptureMetadata(pkg, false), selected, followed, {}, "fixture-allow") { "允许" })
                }
            }
            assertEquals(0, reads)
            assertEquals(0, server.requestCount)
            assertEquals(0, guard.counts.value.unauthorizedReads)
            assertFalse(guard.counts.value.records.toString().contains("私人群"))
            assertFalse(guard.counts.value.records.toString().contains(selected))
        }
    }

    @Test fun summaryIsNotACandidateEvenWhenHeadingMatchesAndSeveralFieldsExist() {
        val guard = CaptureGuard()
        guard.diagnostics(true)
        val meta = CaptureMetadata("com.tencent.mm", true, true, true, true, true, true)
        val allowed = config.withAppConversations("wechat", setOf(rule))
        val body = guard.read(meta, selected, allowed, { fail("汇总不得进入待选列表") }) {
            fail("汇总不得读取正文")
        }
        assertNull(body)
        assertEquals(meta, guard.counts.value.records.single().fields)
        assertEquals(0, guard.counts.value.reads)
    }

    @Test fun styleSenderIsNotProofAndConflictingMetadataCannotDowngradeToHeading() {
        assertNull(trustedConversationTitle(null, null, selected, true))
        assertNull(trustedConversationTitle(selected, "其他群", selected, true))
        assertNull(trustedConversationTitle("微信", null, selected, false))
        assertEquals("其他群", trustedConversationTitle("其他群", null, selected, true))
        assertEquals(selected, trustedConversationTitle(null, selected, null, true))
        assertEquals("项目组(3条)", trustedConversationTitle(null, null, "项目组(3条)", false))
    }

    @Test fun queuedCaptureDoesNotReachParserAfterRevoke() = runBlocking {
        val epoch = CaptureEpoch()
        val queue = Channel<Long>(1)
        queue.send(epoch.current)
        epoch.invalidate()
        epoch.process(queue.receive()) { fail("过期项目不得进入解析或云端") }
    }

    @Test fun revokeAndReauthorizeOnlyProcessTheNewEpoch() = runBlocking {
        val epoch = CaptureEpoch()
        val queue = Channel<Long>(2)
        queue.send(epoch.current)
        epoch.invalidate()
        epoch.invalidate()
        queue.send(epoch.current)
        val handled = mutableListOf<Long>()
        repeat(2) {
            val id = queue.receive()
            epoch.process(id) { handled += id }
        }
        assertEquals(listOf(2L), handled)
    }

    @Test fun revocationWhileWaitingForActualPermitBlocksEvenTokenFetch() = runBlocking {
        MockWebServer().use { server ->
            val cfg = DeepSeekConfig("test", endpointUrl = server.url("/").toString(), timeoutSeconds = 5)
            val holding = CompletableDeferred<Unit>()
            val first = DeepSeekL2Parser(cfg, accessToken = { holding.complete(Unit); awaitCancellation() })
            val holder = launch { first.parse("占用名额", "QQ", null, emptyList()) }
            withTimeout(3000) { holding.await() }
            var allowed = true
            var tokenFetches = 0
            val waiting = DeepSeekL2Parser(cfg, accessToken = { tokenFetches++; "test" })
            val queued = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    waiting.parse("等待名额", "QQ", null, emptyList(), CloudPermission({ allowed }) {
                        fail("不应发送")
                    })
                }.exceptionOrNull()
            }
            assertFalse(queued.isCompleted)
            allowed = false
            holder.cancelAndJoin()
            assertTrue(queued.await() is IOException)
            assertEquals(0, tokenFetches)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun changingEpochItselfCancelsAnInFlightCallAndPreventsPublication() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val observed = AtomicReference<Call>()
            val client = DeepSeekL2Parser.defaultHttpClient().newBuilder().eventListener(object : EventListener() {
                override fun callStart(call: Call) { observed.set(call) }
            }).build()
            val parser = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/").toString()), client = client)
            val epoch = CaptureEpoch()
            val allowed = config.withAppConversations("qq", setOf(rule))
            val ticket = CaptureTicket(epoch.current, qq, "fixture-allow")
            var published = false
            val worker = launch(Dispatchers.IO) {
                epoch.process(ticket.generation) {
                    parser.parse("模拟通知", "QQ", null, emptyList(), CloudPermission({
                        ticket.valid(epoch.current, true, allowed, true)
                    }) {})
                    published = true
                }
            }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            epoch.invalidate() // no manual worker.cancel(): exercise the same path as a whitelist write
            assertTrue(observed.get().isCanceled())
            withTimeout(3000) { worker.join() }
            assertFalse(published)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun replacedListenerCannotDisconnectTheCurrentOwner() {
        val reconnect = NotificationListenerReconnect(Any(), { true }, {})
        val old = Any()
        val current = Any()
        assertFalse(reconnect.attach(old))
        assertTrue(reconnect.attach(current))
        assertFalse(reconnect.owns(old))
        assertFalse(reconnect.detach(old))
        assertTrue(reconnect.owns(current))
        assertTrue(reconnect.detach(current))
        assertFalse(reconnect.detach(current))
    }

    @Test fun staleRebindTimeoutCannotReopenPromptAfterReconnect() {
        val throttle = RebindThrottle()
        assertTrue(throttle.request(100, true, false))
        assertTrue(throttle.stillWaiting(100, true, false))
        assertFalse(throttle.stillWaiting(100, false, false))
        assertFalse(throttle.stillWaiting(100, true, true))
        throttle.reset()
        assertTrue(throttle.request(500, true, false))
        assertFalse(throttle.stillWaiting(100, true, false))
        assertTrue(throttle.stillWaiting(500, true, false))
    }
}
