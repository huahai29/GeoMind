package com.geomind.app

import com.geomind.app.diagnostics.Step
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.HybridParseResult
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.ProposalAction
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** #14 contract only. Synthetic cases, intercepted HTTP bytes, no network or credentials. */
class OfflineGapRoutingTest {
    private val covered = "班会明天下午2点"
    private val missing = "迎新志愿者周末领取服务证"
    private val supplementTitle = "领取志愿服务证"
    private val fixtureTitle = "测试群标题不外发"

    private class FakeCloud(items: JSONArray, private val status: Int = 200) {
        val observed = mutableListOf<JSONObject>()
        var beforeRead: () -> Unit = {}
        private val response = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
            JSONObject().put("content", JSONObject().put("items", items).toString())))).toString()
        private val client = OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> =
                    throw AssertionError("network must not be reachable")
            })
            .addInterceptor { chain ->
                val r = chain.request()
                require(r.url.host == "offline.invalid") { "Unexpected destination" }
                beforeRead()
                val buffer = Buffer()
                requireNotNull(r.body).writeTo(buffer)
                val messages = JSONObject(buffer.readUtf8()).getJSONArray("messages")
                observed += JSONObject(messages.getJSONObject(1).getString("content"))
                Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(status).message("synthetic")
                    .body(response.toResponseBody("application/json".toMediaType())).build()
            }.build()
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig(apiKey = "synthetic", endpointUrl = "https://offline.invalid/test", timeoutSeconds = 3),
            client = client
        ))
    }

    private fun response(quote: String = missing, title: String = supplementTitle) =
        JSONArray().put(JSONObject().put("action", "CREATE").put("evidence_quote", quote).put("patch",
            JSONObject().put("title", title).put("category", "LIFE").put("deadline", "2026-12-20 10:00")))

    private suspend fun route(text: String, fake: FakeCloud?, allow: () -> Boolean = { true }): Pair<HybridParseResult, List<Step>> {
        val stages = mutableListOf<Step>()
        val result = (fake?.router ?: HybridTaskParseRouter()).parseTraced(text, "QQ · $fixtureTitle", null,
            emptyList(), emptyList(), probe = { step, _ -> stages += step }, allowCloud = allow)
        return result to stages
    }
    private fun HybridParseResult.fields() = proposals.map { Triple(it.action, it.patch.title, it.patch.deadlineMillis) }

    @Test fun l1EmptyCanRouteButHumanMustConfirmUnknownRelativeTime() = runBlocking {
        val fake = FakeCloud(response())
        assertTrue(route(missing, null).first.proposals.isEmpty())
        val (parsed, stages) = route(missing, fake)
        assertTrue(Step.CLOUD_ROUTE in stages)
        assertEquals(listOf(missing), fake.observed.map { it.getString("masked_text") })
        assertEquals(0, fake.observed.single().getJSONArray("candidate_tasks").length())
        assertTrue(fake.observed.single().isNull("message_time"))
        assertEquals("SOCIAL_GROUP", fake.observed.single().getString("source_app"))
        assertFalse(fake.observed.single().toString().contains(fixtureTitle))
        assertEquals(supplementTitle, parsed.proposals.single().patch.title)
        assertNull(parsed.proposals.single().patch.deadlineMillis)
        assertTrue(parsed.proposals.single().timeUncertain)
        assertEquals(ProposalAction.NEEDS_REVIEW, parsed.proposals.single().action)
    }

    @Test fun partialWithIndependentBoundarySendsUncoveredOnlyAndPreservesL1() = runBlocking {
        val fake = FakeCloud(response())
        val raw = "$covered；$missing；联系人：合成联系人"
        val (pure, _) = route(raw, null)
        val (hybrid, _) = route(raw, fake)
        assertEquals(listOf(missing), fake.observed.map { it.getString("masked_text") })
        assertEquals(1, pure.proposals.size)
        assertTrue(hybrid.fields().containsAll(pure.fields()))
        assertEquals(2, hybrid.proposals.size)
    }

    @Test fun noAuthorizationOrFullCoverageNeverSends() = runBlocking {
        val fake = FakeCloud(response())
        val (_, deniedSteps) = route(missing, fake) { false }
        val (_, coveredSteps) = route(covered, fake)
        assertTrue(Step.NO_CLOUD_OR_NO_AUTH in deniedSteps)
        assertFalse(Step.CLOUD_ROUTE in coveredSteps)
        assertTrue(fake.observed.isEmpty())
    }

    @Test fun revokedAndServerFailureNeverReplaceLocalState() = runBlocking {
        val raw = "$covered；$missing"
        val expected = route(raw, null).first.fields()
        val revoked = FakeCloud(response())
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        revoked.beforeRead = { allowed.set(false) }
        val (localAfterRevoke, attempted) = route(raw, revoked, allowed::get)
        assertTrue(Step.CLOUD_ROUTE in attempted)
        assertTrue(revoked.observed.isEmpty())
        assertEquals(expected, localAfterRevoke.fields())
        val error = FakeCloud(response(), 500)
        val (localAfterFailure, observed) = route(raw, error)
        assertEquals(1, error.observed.size)
        assertTrue(Step.CLOUD_FALLBACK in observed)
        assertEquals(expected, localAfterFailure.fields())
    }

    @Test fun commaAndSemicolonCoverageAudit() = runBlocking {
        // This probe is intentionally observational while the normal segmenter is being fixed.
        // It should not require the old comma bug to remain present.
        for (sep in listOf("，", "；", "\n", "")) {
            val fake = FakeCloud(response())
            val (initial, _) = route("$covered$sep$missing", null)
            val (result, events) = route("$covered$sep$missing", fake)
            val sawMissing = fake.observed.any { missing in it.getString("masked_text") }
            val name = when (sep) { "，" -> "comma"; "；" -> "semicolon"; "\n" -> "newline"; else -> "none" }
            println("gap14 $name L1=${initial.proposals.size} simulatedRequests=${fake.observed.size} " +
                "missingVisible=$sawMissing merged=${result.proposals.size} events=$events")
            if (sep == "；" || sep == "\n") {
                assertTrue("Pass a confirmed independent missing clause to the synthetic model", sawMissing)
                assertTrue(result.fields().containsAll(initial.fields()))
            }
        }
    }
}
