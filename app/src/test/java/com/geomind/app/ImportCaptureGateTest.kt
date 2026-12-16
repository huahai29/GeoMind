package com.geomind.app

import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.service.ImportCaptureGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ImportCaptureGateTest {
    @Test fun pendingImportCannotSendAfterRevocationAndReenable() = runBlocking {
        MockWebServer().use { server ->
            val gate = ImportCaptureGate()
            val before = gate.ticket(allowCloud = true)
            gate.invalidate()
            val after = gate.ticket(allowCloud = true)
            val parser = DeepSeekL2Parser(DeepSeekConfig("fixture", endpointUrl = server.url("/").toString()))
            assertNull(gate.run(before) {
                parser.parse("合成课程调整", "导入", null, emptyList(), gate.permission(before) { true })
            })
            assertEquals(0, server.requestCount)
            assertFalse(gate.allowsCloud(before))
            assertTrue(gate.allowsCloud(after))
        }
    }

    @Test fun queuedTokenWaitIsCancelledWithoutUploadingSyntheticText() = runBlocking {
        MockWebServer().use { server ->
            val gate = ImportCaptureGate()
            val ticket = gate.ticket(allowCloud = true)
            val tokenFetchStarted = CompletableDeferred<Unit>()
            val tokenRelease = CompletableDeferred<String>()
            val parser = DeepSeekL2Parser(DeepSeekConfig("", endpointUrl = server.url("/").toString()),
                accessToken = {
                    tokenFetchStarted.complete(Unit)
                    tokenRelease.await()
                })
            val result = async {
                gate.run(ticket) {
                    parser.parse("合成课程调整", "导入", null, emptyList(), gate.permission(ticket) { true })
                }
            }
            withTimeout(3_000) { tokenFetchStarted.await() }
            gate.invalidate()
            tokenRelease.complete("fixture")
            assertNull(withTimeout(3_000) { result.await() })
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun alreadySentRequestIsCancelledAndCannotPublishAfterReenable() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val call = AtomicReference<Call>()
            val client = DeepSeekL2Parser.defaultHttpClient().newBuilder().eventListener(object : EventListener() {
                override fun callStart(started: Call) { call.set(started) }
            }).build()
            val parser = DeepSeekL2Parser(DeepSeekConfig("fixture", endpointUrl = server.url("/").toString()), client = client)
            val gate = ImportCaptureGate()
            val ticket = gate.ticket(allowCloud = true)
            var published = false
            val parsed = async {
                gate.run(ticket) {
                    parser.parse("合成课程调整", "导入", null, emptyList(), gate.permission(ticket) { true })
                    published = true
                }
            }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            gate.invalidate()
            assertTrue(gate.allowsCloud(gate.ticket(allowCloud = true)))
            assertNull(withTimeout(3_000) { parsed.await() })
            assertTrue(call.get().isCanceled())
            assertFalse(published)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun aRestoredShareTicketDoesNotInheritCloudEvenWithCurrentConnection() = runBlocking {
        val gate = ImportCaptureGate()
        val restored = gate.ticket(allowCloud = false)
        assertEquals(false, gate.run(restored) { gate.permission(restored) { true }.invoke() })
    }
}
