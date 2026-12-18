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
    private val model by lazy {
        val path = "src/debug/assets/" + com.geomind.app.engine.PortableIntentClassifier.ASSET_PATH
        com.geomind.app.engine.PortableIntentClassifier.fromJson(
            listOf(java.io.File(path), java.io.File("app", path)).first { it.isFile }.readText())
    }

    @Test fun automaticAssistIsIndependentAndOnlyProposes() = runBlocking {
        val text = "明天出门记得带伞"
        val router = HybridTaskParseRouter()
        assertTrue(router.parse(text, "粘贴", null, emptyList(), emptyList()).proposals.isEmpty())
        val fake = FakeCloud(JSONArray())
        val stages = mutableListOf<Step>()
        val result = fake.router.parseTraced(text, "粘贴", null, emptyList(), emptyList(),
            probe = { s, _ -> stages += s }, assist = model)
        assertTrue(fake.observed.isEmpty())
        assertTrue(Step.ASSIST_SCORE in stages)
        val candidate = result.proposals.single()
        assertEquals("L1.5_LOCAL", candidate.routeLayer)
        assertEquals(ProposalAction.CREATE, candidate.action)
        assertNull(candidate.patch.deadlineMillis)
        assertNull(candidate.targetTask)
        val denied = fake.router.parseTraced("明天出门记得带伞。今天食堂的饭真好吃", "QQ", null,
            emptyList(), emptyList(), probe = null, assist = model, allowCloud = { false })
        assertTrue(fake.observed.isEmpty())
        assertEquals("L1.5_LOCAL", denied.proposals.single().routeLayer)
    }

    @Test fun mixedAssistAndSafeSkips() = runBlocking {
        suspend fun parse(text: String) = HybridTaskParseRouter().parseTraced(
            text, "粘贴", null, emptyList(), emptyList(), probe = null, assist = model).proposals
        val mixed = parse("明天下午三点去体育馆参加体测。宿舍快没电了，记得明天充五十块")
        assertEquals(2, mixed.size)
        assertEquals(1, mixed.count { it.routeLayer == "L1.5_LOCAL" })
        for (sample in listOf("验证码123456，明天出门记得带伞", "今天食堂的饭真好吃", "明天不用带伞了", "明天出门记得带伞吗？")) {
            assertTrue(sample, parse(sample).none { it.routeLayer == "L1.5_LOCAL" })
        }
    }

    @Test fun scopedTimeAndOffice() {
        val time = java.time.LocalDate.of(2026, 12, 17).atStartOfDay(java.time.ZoneId.systemDefault())
        val reference = time.toInstant().toEpochMilli()
        val text = "明天上午九点去图书馆还书下午三点去体育馆参加体测晚上八点去教学楼A301开班会"
        val parser = com.geomind.app.engine.LocalTaskParser(nowMillis = { reference })
        val rows = parser.parsePastedText(text, "粘贴", null, emptyList(), emptyList(), reference)
        assertEquals(listOf(9,15,20).map { time.plusDays(1).plusHours(it.toLong()).toInstant().toEpochMilli() },
            rows.map { it.patch.deadlineMillis })
        assertTrue(rows.all { it.sourceTimestampMillis == null })
        assertEquals("辅导员办公室", com.geomind.app.engine.CampusNotice.place(
            "周五之前把实习协议交到辅导员办公室", emptyList()).name)
    }

    @Test fun version32Replay() = runBlocking {
        val base = java.time.LocalDate.of(2026,12,18).atStartOfDay(java.time.ZoneId.systemDefault())
        suspend fun parse(text: String) = HybridTaskParseRouter().parseTraced(text,"粘贴",null,emptyList(),emptyList(),
            referenceTimestampMillis = base.toInstant().toEpochMilli(), probe = null, assist = model).proposals
        val three = parse("明天上午十点在教学楼B301进行高等数学补课，后天下午四点在南区田径场参加体测，下周一晚上八点前提交计算机组成原理实验报告。")
        assertEquals(three.toString(), listOf("高等数学补课","体测","提交计算机组成原理实验报告"), three.map { it.patch.title })
        assertEquals(listOf(34L,64L,92L).map { base.plusHours(it).toInstant().toEpochMilli() }, three.map { it.patch.deadlineMillis })
        val db = parse("上周布置的那个数据库小项目大家抓紧弄一下，周五晚上九点之前丢到群文件里面。").single()
        assertEquals("提交数据库小项目", db.patch.title)
        assertEquals(base.plusHours(21).toInstant().toEpochMilli(), db.patch.deadlineMillis)
        val umbrella = parse("明天出门记得带伞").single()
        assertEquals("出门带伞", umbrella.patch.title)
        assertNull(umbrella.patch.deadlineMillis)
        assertTrue(umbrella.patch.detailAppend.orEmpty().contains("2026-12-19"))
    }

    @Test fun labelsAndNegatives() = runBlocking {
        suspend fun parse(text: String) = HybridTaskParseRouter().parseTraced(text, "粘贴", null, emptyList(), emptyList(),
            probe = null, assist = model).proposals
        for (t in listOf("小王明天上午九点要去参加研究生复试，希望他能够顺利通过。","最近降温比较厉害，大家注意保暖。"))
            assertTrue(t,parse(t).isEmpty())
        assertFalse(com.geomind.app.engine.IntentSummary.irrelevant("小王明天参加面试，请你帮他把材料带来"))
        val cases = mapOf("各位同学，明天上午九点在教学楼C205召开班级会议，请班干部提前十分钟到场。" to "班级会议",
            "数据库课程设计请于后天晚上十点前提交到学习通。" to "提交数据库课程设计",
            "另外，下周一上午十点需要到校医院领取体检报告。" to "领取体检报告",
            "请大家在周五之前完成个人信息核对" to "核对个人信息",
            "宿舍快没电了，记得明天充五十块" to "宿舍电费充值")
        cases.forEach { (t,expected) -> assertEquals(t,expected,parse(t).single().patch.title) }
        assertEquals("学校西门快递站",parse("【顺丰速运】您的快递已到学校西门快递站，取件码6-2-193，请于后天下午六点前领取。").single().patch.placeKeyword)
    }

    @Test fun polishingMayOnlyShortenTheTitle() = runBlocking {
        val text = "明天下午两点记得去图书馆把上次借给同学的那份资料拿回来"
        val fake = FakeCloud(response(text, "资料拿回来"))
        suspend fun run(enabled: Boolean) = fake.router.parseTraced(text, "粘贴", 1797585267128L,
            emptyList(), emptyList(), probe = null, assist = model, polish = enabled).proposals.single()
        val original = run(false)
        assertTrue(fake.observed.isEmpty())
        val revised = run(true)
        assertEquals("资料拿回来", revised.patch.title)
        assertEquals(original.patch.copy(title = revised.patch.title), revised.patch)
        assertEquals(original.action, revised.action)
    }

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
