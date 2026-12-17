package com.geomind.app

import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskUpdateEngine
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Phase 2A 离线契约与隐私安全单元测试（无需联网，每次构建必跑）：
 * 1. 使用真实 OkHttp + MockWebServer 拦截实际序列化后的 HTTP JSON 请求体，
 *    对新消息和候选事项字段中的手机号、取件码、长编号、真实数据库主键 ID 做 0 泄露断言；
 * 2. 验证多事项拆分（UPDATE + CREATE）、detail_replace 替换旧码保留柜号；
 * 3. 验证 STALE_SOURCE 单调时间守卫、message_time == null 未知时间守卫、L2 失败降级 L1。
 */
class DeepSeekL2ContractTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun testSerializedHttpRequestBodyHasZeroPrivacyLeakAndLosslessLocalRestore() = runBlocking {
        val modelReplyJson = JSONObject().put(
            "items",
            org.json.JSONArray().put(
                JSONObject().apply {
                    put("action", "UPDATE")
                    put("target_temp_id", "T1")
                    put(
                        "patch",
                        JSONObject().apply {
                            put("title", JSONObject.NULL)
                            put("detail_append", "超时收费预警")
                            put("detail_replace", "取件码：<CODE_1>")
                            put("category", JSONObject.NULL)
                            put("deadline", JSONObject.NULL)
                            put("place_keyword", "5号楼丰巢柜")
                        }
                    )
                    put("time_uncertain", false)
                    put("change_summary", "快递换柜至5号楼丰巢柜并更新取件码<CODE_1>")
                    put("evidence_quote", "包裹已转放5号楼丰巢柜，新取件码<CODE_1>，超18小时收费，联系<PHONE_1>")
                }
            )
        )
        val completionEnvelope = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put("content", modelReplyJson.toString())
                )
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(completionEnvelope.toString()))

        val now = 1_796_970_000_000L
        val candidateDelivery = TaskEntity(
            id = 987654L,
            title = "东区丰巢取快递",
            detail = "丰巢3号柜，取件码：3-2-104，联系18611223344",
            category = TaskCategory.DELIVERY,
            placeKeyword = "东区菜鸟驿站",
            sourceTimestampMillis = now - 3600_000L
        )
        val candidateOtherWithId = TaskEntity(
            id = 445566L,
            title = "教务核对学号202301045678",
            detail = "顺手拿包裹A2-19-07",
            category = TaskCategory.LIFE,
            sourceTimestampMillis = now - 7200_000L
        )

        val parser = DeepSeekL2Parser(
            config = DeepSeekConfig(
                apiKey = "test-only-key",
                endpointUrl = server.url("/chat/completions").toString()
            )
        )

        val proposals = parser.parse(
            rawText = "【丰巢】您的包裹已转放5号楼丰巢柜，新取件码884210，超18小时收费，联系13987654321",
            sourceApp = "QQ · 仅用于测试的私密群名",
            messageTimestampMillis = now,
            activeTasks = listOf(candidateDelivery, candidateOtherWithId)
        )

        // 核心断言：拦截真正通过 OkHttp 序列化发出的 HTTP 请求体，验证所有敏感值与真实主键 ID 0 出现
        val recordedRequest = server.takeRequest()
        val serializedBody = recordedRequest.body.readUtf8()

        val forbiddenSecrets = listOf(
            "13987654321",   // 新消息手机号
            "18611223344",   // 候选事项 detail 里的手机号
            "884210",        // 新消息新取件码
            "3-2-104",       // 候选事项旧取件码
            "A2-19-07",      // 另一条候选事项的无前缀取件码
            "202301045678",  // 候选事项学号
            "987654",        // 真实数据库主键 ID
            "445566",        // 真实数据库主键 ID
            "仅用于测试的私密群名",
            "known_places",
            "教务核对"
        )
        for (secret in forbiddenSecrets) {
            assertFalse("实际外发 HTTP 请求体绝不能包含敏感值: $secret", serializedBody.contains(secret))
        }
        assertTrue(serializedBody.contains("<PHONE_1>"))
        assertTrue(serializedBody.contains("SOCIAL_GROUP"))
        assertTrue(serializedBody.contains("<CODE_1>"))
        assertFalse(serializedBody.contains("T1"))
        assertEquals("deepseek-flash", JSONObject(serializedBody).getString("model"))

        // 验证本地无损还原 + detail_replace 替换旧码同时保留柜号
        assertEquals(1, proposals.size)
        val item = proposals.first()
        assertEquals(ProposalAction.UPDATE, item.action)
        assertEquals(987654L, item.targetTask?.id)
        assertEquals("取件码：884210", item.patch.detailReplace)
        assertTrue(item.evidenceQuote.contains("884210"))
        assertTrue(item.evidenceQuote.contains("13987654321"))

        val updated = TaskUpdateEngine.applyProposalUpdate(
            old = candidateDelivery,
            proposal = item,
            knownPlaces = emptyList(),
            nowMillis = now
        ).updatedTask
        assertTrue(updated.detail.contains("丰巢3号柜"))
        assertTrue(updated.detail.contains("884210"))
        assertFalse(updated.detail.contains("3-2-104"))
        assertTrue(updated.detail.contains("超时收费预警"))
    }

    @Test
    fun testL2EnforcesStaleGuardAndUnknownMessageTimeGuardLocally() = runBlocking {
        val now = 1_796_970_000_000L
        val existing = TaskEntity(
            id = 10L,
            title = "大物实验课",
            detail = "带预习报告",
            category = TaskCategory.CLASS_VENUE,
            placeKeyword = "实验楼B301",
            sourceTimestampMillis = now
        )

        // 场景 1：即使模型误返回 UPDATE，本地单调时间守卫仍强制拦截为 STALE_SOURCE
        val updateJson = """
            {"choices":[{"message":{"content":"{\"items\":[{\"action\":\"UPDATE\",\"target_temp_id\":\"T1\",\"patch\":{\"place_keyword\":\"三教204\"},\"time_uncertain\":false,\"change_summary\":\"改回三教204\",\"evidence_quote\":\"大物实验仍在三教204\"}]}"}}]}
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(updateJson))

        val parser = DeepSeekL2Parser(
            config = DeepSeekConfig(
                apiKey = "test-only-key",
                endpointUrl = server.url("/chat/completions").toString()
            )
        )
        val staleResult = parser.parse(
            rawText = "大物实验仍在三教204",
            sourceApp = "旧截图",
            messageTimestampMillis = now - 3600_000L,
            activeTasks = listOf(existing)
        )
        assertEquals(1, staleResult.size)
        assertEquals(ProposalAction.STALE_SOURCE, staleResult.first().action)
        server.takeRequest()

        // 场景 2：消息时间未知（messageTimestampMillis == null）时，即使模型臆测了明天日期，本地守卫必须清空 deadline 并标 timeUncertain=true
        val guessedDateJson = """
            {"choices":[{"message":{"content":"{\"items\":[{\"action\":\"UPDATE\",\"target_temp_id\":\"T1\",\"patch\":{\"deadline\":\"2026-12-12 10:00\",\"place_keyword\":\"体育馆二楼\"},\"time_uncertain\":false,\"change_summary\":\"改时间和地点\",\"evidence_quote\":\"明天上午10点改在体育馆二楼\"}]}"}}]}
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(guessedDateJson))

        val unknownTimeResult = parser.parse(
            rawText = "大物实验课，明天上午10点改在体育馆二楼",
            sourceApp = "相册截图(时间未知)",
            messageTimestampMillis = null,
            activeTasks = listOf(existing)
        )
        val recordedUnknownReq = server.takeRequest().body.readUtf8()
        assertTrue(recordedUnknownReq.contains("\\\"message_time\\\":null"))
        assertEquals(1, unknownTimeResult.size)
        assertNull(unknownTimeResult.first().patch.deadlineMillis)
        assertTrue(unknownTimeResult.first().timeUncertain)
        assertNull(unknownTimeResult.first().sourceTimestampMillis)
    }

    @Test
    fun testHybridRouterUsesL1ForSimpleDeliveryAndFallsBackWhenL2Errors() = runBlocking {
        val now = Calendar.getInstance().timeInMillis
        val l2 = DeepSeekL2Parser(
            config = DeepSeekConfig(
                apiKey = "test-only-key",
                endpointUrl = server.url("/chat/completions").toString()
            )
        )
        val router = HybridTaskParseRouter(LocalTaskParser(), l2)

        // 1. 标准单句新快递短信 -> 直接 0ms 走 L1，不发起任何 HTTP 请求
        val simpleResult = router.parse(
            rawText = "【菜鸟驿站】您的包裹已到东区菜鸟驿站，凭取件码 3-2-104 领取",
            sourceApp = "短信",
            messageTimestampMillis = now,
            activeTasks = emptyList(),
            knownPlaces = emptyList()
        )
        assertEquals(HybridTaskParseRouter.ROUTE_LAYER_L1, simpleResult.routeLayer)
        assertEquals(1, simpleResult.proposals.size)
        assertEquals(0, server.requestCount)

        // 2. 复杂多事项调课消息，当 L2 返回 500 时 -> 自动降级到 L1，不崩溃且仍有解析结果
        server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))
        val existingClass = TaskEntity(
            id = 1L,
            title = "大物实验课",
            detail = "带预习报告",
            category = TaskCategory.CLASS_VENUE,
            placeKeyword = "三教204",
            sourceTimestampMillis = now - 60_000L
        )
        val fallbackResult = router.parse(
            rawText = "明天上午的大物实验改到实验楼B301；另外体测补测明天下午4点在南区操场，必带校园卡；迎新志愿者周末领取服务证",
            sourceApp = "QQ群",
            messageTimestampMillis = now,
            activeTasks = listOf(existingClass),
            knownPlaces = emptyList()
        )
        assertEquals(1, server.requestCount)
        assertEquals(HybridTaskParseRouter.ROUTE_LAYER_L1, fallbackResult.routeLayer)
        assertTrue(fallbackResult.fallbackReason != null)
        assertEquals(2, fallbackResult.proposals.size)
    }

    @Test
    fun hybridRoutingSupplementsAComplexNotificationWithoutReplacingLocalResults() = runBlocking {
        val local = "班会明天下午2点"
        val additional = "迎新志愿者周末领取服务证"
        val items = org.json.JSONArray().apply {
            put(org.json.JSONObject().put("action", "CREATE").put("evidence_quote", additional)
                .put("patch", org.json.JSONObject().put("title", "领取志愿服务证").put("category", "LIFE")))
        }
        val message = org.json.JSONObject().put("content", org.json.JSONObject().put("items", items).toString())
        val response = org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", message)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(response.toString()))
        val cloud = DeepSeekL2Parser(DeepSeekConfig("test-only-relay-token", endpointUrl = server.url("/chat/completions").toString()))
        val body = "$local；收件地址是示例小区；请到示例路123号签收；联系人：测试联系人；群名：示例讨论组；@测试同学；$additional"
        val result = HybridTaskParseRouter(LocalTaskParser(), cloud).parse(
            "私密通知标题：$body", "QQ · 示例群", System.currentTimeMillis(),
            listOf(TaskEntity(title = "仅保存在本机的任务")), emptyList(), cloudBody = body
        )
        assertTrue(result.fallbackReason != null)
        assertEquals(listOf("班会", "领取志愿服务证"), result.proposals.map { it.patch.title })
        assertEquals(listOf(HybridTaskParseRouter.ROUTE_LAYER_L1, DeepSeekL2Parser.ROUTE_LAYER_L2), result.proposals.map { it.routeLayer })
        val request = server.takeRequest()
        assertEquals("Bearer test-only-relay-token", request.getHeader("Authorization"))
        val requestText = request.body.readUtf8()
        for (privateText in listOf("示例群", "示例讨论组", "测试同学", "示例小区", "示例路123号", "测试联系人", "仅保存在本机", "私密通知标题", local)) {
            assertFalse(requestText.contains(privateText))
        }
        val userJson = JSONObject(JSONObject(requestText).getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals(additional, userJson.getString("masked_text"))
        assertEquals(0, userJson.getJSONArray("candidate_tasks").length())

        var checks = 0
        val revoked = HybridTaskParseRouter(LocalTaskParser(), cloud).parse("$local；$additional", "QQ",
            System.currentTimeMillis(), emptyList(), emptyList()) { ++checks == 1 }
        assertEquals(listOf("班会"), revoked.proposals.map { it.patch.title })
        assertEquals(2, checks)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun tokenRefreshCountsTowardsTotalDeadline() = runBlocking {
        val parser = DeepSeekL2Parser(
            DeepSeekConfig("", endpointUrl = server.url("/").toString(), timeoutSeconds = 1),
            accessToken = { kotlinx.coroutines.awaitCancellation() }
        )
        val result = kotlinx.coroutines.withTimeout(5_000) {
            HybridTaskParseRouter(l2Parser = parser).parse(
                "迎新志愿者周末领取服务证", "QQ", null, emptyList(), emptyList()
            )
        }
        assertTrue(result.fallbackReason != null)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun privateOnlyBodyRequestsLocalReviewWithoutNetwork() = runBlocking {
        val cloud = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/chat").toString()))
        val result = HybridTaskParseRouter(l2Parser = cloud).parse(
            "群名：示例群；联系人：王同学；地址：示例小区", "QQ", null, emptyList(), emptyList()
        )
        assertEquals(HybridTaskParseRouter.ROUTE_LAYER_L1, result.routeLayer)
        assertTrue(result.fallbackReason != null)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun invalidCloudItemsFallBackToLocalProposals() = runBlocking {
        val additional = "迎新志愿者周末领取服务证"
        fun item(quote: String, title: String) = JSONObject().put("action", "CREATE")
            .put("evidence_quote", quote).put("patch", JSONObject().put("title", title))
        fun reply(items: JSONArray): String {
            val message = JSONObject().put("content", JSONObject().put("items", items).toString())
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message))).toString()
        }
        val replies = listOf(
            reply(JSONArray().put(item("无关事项明天开会", "伪造事项"))),
            reply(JSONArray().put(item(additional, "字".repeat(121)))),
            reply(JSONArray(List(13) { item(additional, "领取服务证") })),
            reply(JSONArray().put(item(additional, "领取服务证"))) + " ".repeat(128 * 1024)
        )
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig("test-only-key", endpointUrl = server.url("/").toString())
        ))
        for (body in replies) {
            server.enqueue(MockResponse().setBody(body))
            val result = router.parse("班会明天下午2点；$additional", "QQ", null, emptyList(), emptyList())
            assertEquals(listOf("班会"), result.proposals.map { it.patch.title })
            assertEquals(HybridTaskParseRouter.ROUTE_LAYER_L1, result.routeLayer)
            assertTrue(result.fallbackReason != null)
        }
        assertEquals(replies.size, server.requestCount)
    }

    @Test
    fun cancelingCloudParseCancelsItsHttpCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val observedCall = AtomicReference<Call>()
        val client = DeepSeekL2Parser.defaultHttpClient().newBuilder().eventListener(object : EventListener() {
            override fun callStart(call: Call) {
                observedCall.set(call)
            }
        }).build()
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig("test-only-key", endpointUrl = server.url("/").toString()), client = client
        ))
        var published = false
        val parsing = launch {
            router.parse("迎新志愿者周末领取服务证", "QQ", null, emptyList(), emptyList())
            published = true
        }
        val request = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
        val concurrentResult = router.parse(
            "Another notice to parse", "QQ", null, emptyList(), emptyList()
        )
        assertTrue(concurrentResult.fallbackReason != null)
        assertEquals(1, server.requestCount)
        parsing.cancelAndJoin()
        assertTrue(request != null)
        assertTrue(observedCall.get().isCanceled())
        assertFalse(published)
    }

    @Test
    fun oversizedCloudRequestDoesNotReachTheNetwork() = runBlocking {
        val parser = DeepSeekL2Parser(
            DeepSeekConfig("test-only-key", endpointUrl = server.url("/").toString())
        )
        val failure = runCatching {
            parser.parse("x".repeat(32 * 1024), "QQ", null, emptyList())
        }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun changeIsLinkedOnlyOnDeviceAndConversationIsIgnored() = runBlocking {
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig("test", endpointUrl = server.url("/").toString())
        ))
        val task = TaskEntity(id = 7788, title = "毕业照", detail = "只在本机的私人备注", sourceTimestampMillis = 1)
        val tasks = listOf(task)
        assertTrue(router.parse("我六点下课", "QQ", 2, tasks, emptyList()).proposals.isEmpty())
        assertEquals(0, server.requestCount)
        val quote = "毕业照集合延后通知"
        val item = JSONObject().put("action","UPDATE").put("subject","毕业照")
            .put("evidence_quote", quote).put("keep","地点").put("reason","补充")
            .put("patch", JSONObject().put("detail_append","携带相机").put("place_keyword","不应采用"))
        val content = JSONObject().put("items", JSONArray().put(item)).toString()
        server.enqueue(MockResponse().setBody(JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content)))).toString()))
        val parsed = router.parse(quote, "QQ", 2, tasks, emptyList()).proposals.single()
        assertEquals(ProposalAction.UPDATE, parsed.action)
        assertEquals(task, parsed.targetTask)
        assertNull(parsed.patch.placeKeyword)
        assertFalse(server.takeRequest().body.readUtf8().contains(task.detail))
    }

    @Test
    fun mixedUpdateAndCreateUseSeparateEvidenceAndOneTrustedClock() = runBlocking {
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig("test", endpointUrl = server.url("/").toString())
        ))
        val date = java.time.LocalDate.of(2030, 1, 2)
        val zone = java.time.ZoneId.systemDefault()
        val sent = date.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val quote = "大物实验课改到实验楼B301，记得带纸质预习报告和学生证"
        val next = "顺便通知下周一下午4点在图书馆报告厅开创新创业宣讲会"
        val item = JSONObject().put("action", "UPDATE").put("subject", "大物实验课")
            .put("evidence_quote", quote).put("patch", JSONObject()
                .put("deadline", "2030-01-07 16:00").put("place_keyword", "实验楼B301")
                .put("detail_append", "必带纸质预习报告和学生证"))
        val content = JSONObject().put("items", JSONArray().put(item)).toString()
        server.enqueue(MockResponse().setBody(JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content)))).toString()))
        val items = router.parse(quote + "；" + next, "QQ", sent, emptyList(), emptyList()).proposals
        assertEquals(2, items.size)
        val change = items.first()
        assertEquals(DeepSeekL2Parser.ROUTE_LAYER_L2, change.routeLayer)
        assertEquals(ProposalAction.UPDATE, change.pendingAction)
        assertEquals("实验楼B301", change.patch.placeKeyword)
        assertEquals("必带/要求：纸质预习报告和学生证", change.patch.detailAppend)
        assertNull(change.patch.deadlineMillis)
        assertEquals(ProposalAction.CREATE, items.last().action)
        assertEquals("图书馆报告厅", items.last().patch.placeKeyword)
        assertEquals(date.plusDays(5).atTime(16, 0).atZone(zone).toInstant().toEpochMilli(),
            items.last().patch.deadlineMillis)
        assertTrue(items.all { it.referenceTimestampMillis == sent })
        assertFalse(server.takeRequest().body.readUtf8().contains("图书馆报告厅"))
    }

    @Test
    fun slowCloudReplyFallsBackWithinCallDeadline() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val router = HybridTaskParseRouter(l2Parser = DeepSeekL2Parser(
            DeepSeekConfig("test-only-key", endpointUrl = server.url("/").toString(), timeoutSeconds = 1)
        ))
        val result = router.parse(
            "班会明天下午2点；迎新志愿者周末领取服务证", "QQ", null, emptyList(), emptyList()
        )
        assertEquals(listOf("班会"), result.proposals.map { it.patch.title })
        assertTrue(result.fallbackReason != null)
        assertEquals(1, server.requestCount)
    }
}
