package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Phase 2A 真实 DeepSeek L2 样本评测套件（手工转写固定样本集 -> 纯 L2 分子/分母指标）：
 * - 默认单测跳过，避免离线或无 Key 时误消耗额度；
 * - 通过 -DrunLiveDeepSeekEval=true 触发真实调用，并挂 OkHttp 拦截器对每一条实际序列化发往 api.deepseek.com 的请求体做 0 隐私泄露断言。
 */
class Phase2ALiveEvaluationTest {

    @Test
    fun runLiveDeepSeekPhase2AEvaluation() {
        val enabled = System.getProperty("runLiveDeepSeekEval")?.equals("true", ignoreCase = true) == true
        assumeTrue("设置 -DrunLiveDeepSeekEval=true 以运行真实 DeepSeek L2 样本评测", enabled)

        val (apiKey, model) = loadLocalSecrets()
        assumeTrue("secrets.properties 未配置 DEEPSEEK_API_KEY", apiKey.isNotBlank())

        val datasetText = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("phase2a_samples.json")
        ) { "缺少 phase2a_samples.json" }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val dataset = JSONObject(datasetText)

        val knownPlaces = mutableListOf<PlaceEntity>()
        val placeArr = dataset.getJSONArray("known_places")
        for (i in 0 until placeArr.length()) {
            knownPlaces.add(PlaceEntity(id = (i + 1).toLong(), name = placeArr.getString(i), latitude = 34.245, longitude = 108.912))
        }

        val samples = dataset.getJSONArray("samples")
        var totalSamples = 0
        var passedSamples = 0
        var expectedChangeTotal = 0
        var matchedChangeCount = 0
        var missedChangeCount = 0
        var proposedMergeTotal = 0
        var falseMergeCount = 0
        var privacyCheckedRequests = 0
        var privacyLeakCount = 0

        val reportLines = mutableListOf<String>()

        for (i in 0 until samples.length()) {
            val sample = samples.getJSONObject(i)
            val sampleId = sample.getString("id")
            val tag = sample.getString("category_tag")
            val sourceApp = sample.getString("source_app")
            val rawText = sample.getString("raw_text")
            val msgTimeStr = if (sample.isNull("message_time")) null else sample.optString("message_time")
            val msgTimeMillis = parseDateTime(msgTimeStr)

            val activeTasks = mutableListOf<TaskEntity>()
            val taskArr = sample.getJSONArray("active_tasks")
            for (t in 0 until taskArr.length()) {
                val tobj = taskArr.getJSONObject(t)
                activeTasks.add(
                    TaskEntity(
                        id = tobj.getLong("id"),
                        title = tobj.getString("title"),
                        detail = tobj.getString("detail"),
                        category = TaskCategory.valueOf(tobj.getString("category")),
                        placeKeyword = if (tobj.isNull("place_keyword")) null else tobj.optString("place_keyword"),
                        deadlineMillis = if (tobj.isNull("deadline")) null else parseDateTime(tobj.optString("deadline")),
                        sourceTimestampMillis = parseDateTime(tobj.getString("source_time")) ?: 0L
                    )
                )
            }

            val forbiddenLeaks = mutableListOf<String>()
            val leakArr = sample.getJSONArray("forbidden_leaks")
            for (k in 0 until leakArr.length()) {
                forbiddenLeaks.add(leakArr.getString(k))
            }

            // 拦截实际发往 DeepSeek 的序列化 HTTP 请求体，断言 0 隐私泄露（绝不打印敏感正文）
            val capturedLeaks = mutableListOf<String>()
            val privacyAuditInterceptor = Interceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val bodyStr = buf.readUtf8()
                privacyCheckedRequests++
                for (secret in forbiddenLeaks) {
                    if (bodyStr.contains(secret)) {
                        capturedLeaks.add(secret)
                    }
                }
                chain.proceed(req)
            }

            val client = OkHttpClient.Builder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .addInterceptor(privacyAuditInterceptor)
                .build()

            val parser = DeepSeekL2Parser(
                config = DeepSeekConfig(apiKey = apiKey, model = model),
                client = client
            )

            val startNs = System.nanoTime()
            val actualItems = parser.parse(
                rawText = rawText,
                sourceApp = sourceApp,
                messageTimestampMillis = msgTimeMillis,
                activeTasks = activeTasks,
                knownPlaces = knownPlaces
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            if (capturedLeaks.isNotEmpty()) {
                privacyLeakCount += capturedLeaks.size
            }

            val expectedArr = sample.getJSONArray("expected")
            totalSamples++

            // 统计合并类提议与错合并率（错合并数 / 系统提出的合并数）
            val expectedMergeTargets = mutableSetOf<Long>()
            for (e in 0 until expectedArr.length()) {
                val eobj = expectedArr.getJSONObject(e)
                val act = ProposalAction.valueOf(eobj.getString("action"))
                if (act == ProposalAction.UPDATE || act == ProposalAction.DUPLICATE || act == ProposalAction.STALE_SOURCE) {
                    expectedMergeTargets.add(eobj.getLong("target_task_id"))
                }
                if (act == ProposalAction.UPDATE || act == ProposalAction.STALE_SOURCE) {
                    expectedChangeTotal++
                }
            }

            for (actual in actualItems) {
                if (actual.action == ProposalAction.UPDATE || actual.action == ProposalAction.DUPLICATE) {
                    proposedMergeTotal++
                    val tid = actual.targetTask?.id
                    if (tid == null || tid !in expectedMergeTargets) {
                        falseMergeCount++
                    }
                }
            }

            val failureReasons = mutableListOf<String>()
            if (capturedLeaks.isNotEmpty()) {
                failureReasons.add("隐私泄露:${capturedLeaks.size}项")
            }

            if (expectedArr.length() == 0) {
                if (actualItems.isNotEmpty()) {
                    failureReasons.add("期望空列表，实际返回 ${actualItems.size} 条")
                }
            } else {
                for (e in 0 until expectedArr.length()) {
                    val eobj = expectedArr.getJSONObject(e)
                    val expAction = ProposalAction.valueOf(eobj.getString("action"))
                    val expTargetId = if (eobj.has("target_task_id")) eobj.getLong("target_task_id") else null

                    val matched = actualItems.firstOrNull { item ->
                        item.action == expAction && (expTargetId == null || item.targetTask?.id == expTargetId)
                    }
                    if (matched == null) {
                        if (expAction == ProposalAction.UPDATE || expAction == ProposalAction.STALE_SOURCE) {
                            missedChangeCount++
                        }
                        failureReasons.add("缺少期望条目(action=$expAction, target=$expTargetId), 实际=${summarizeItems(actualItems)}")
                        continue
                    }

                    if (expAction == ProposalAction.UPDATE || expAction == ProposalAction.STALE_SOURCE) {
                        matchedChangeCount++
                    }

                    if (eobj.has("must_place_contains")) {
                        val kw = eobj.getString("must_place_contains")
                        if (matched.patch.placeKeyword?.contains(kw) != true) {
                            failureReasons.add("placeKeyword 应含「$kw」，实际=${matched.patch.placeKeyword}")
                        }
                    }
                    if (eobj.optBoolean("deadline_must_be_null", false) && matched.patch.deadlineMillis != null) {
                        failureReasons.add("deadline 应为 null，实际非空")
                    }
                    if (eobj.optBoolean("must_deadline_non_null", false) && matched.patch.deadlineMillis == null) {
                        failureReasons.add("deadline 应非空，实际为 null")
                    }
                    if (eobj.optBoolean("must_time_uncertain", false) && !matched.timeUncertain) {
                        failureReasons.add("timeUncertain 应为 true")
                    }
                    if (eobj.has("must_detail_replace_contains")) {
                        val rep = eobj.getString("must_detail_replace_contains")
                        val ok = matched.patch.detailReplace?.contains(rep) == true ||
                            matched.patch.detailAppend?.contains(rep) == true
                        if (!ok) {
                            failureReasons.add("detail_replace 应含「$rep」，实际 replace=${matched.patch.detailReplace}, append=${matched.patch.detailAppend}")
                        }
                    }
                    if (eobj.has("must_title_or_quote_contains")) {
                        val kw = eobj.getString("must_title_or_quote_contains")
                        val ok = matched.patch.title?.contains(kw) == true || matched.evidenceQuote.contains(kw)
                        if (!ok) {
                            failureReasons.add("title/quote 应含「$kw」，实际 title=${matched.patch.title}")
                        }
                    }
                }
            }

            val passed = failureReasons.isEmpty()
            if (passed) passedSamples++
            reportLines.add(
                String.format(
                    Locale.ROOT,
                    "[%s] %s (%s) | %dms | items=%d | %s",
                    if (passed) "PASS" else "FAIL",
                    sampleId,
                    tag,
                    elapsedMs,
                    actualItems.size,
                    if (passed) summarizeItems(actualItems) else failureReasons.joinToString("; ")
                )
            )
        }

        val summary = buildString {
            appendLine("=== Phase 2A DeepSeek ($model) 真实样本评测汇总（分子/分母） ===")
            reportLines.forEach { appendLine(it) }
            appendLine("----------------------------------------------------------")
            appendLine("整样本通过率: $passedSamples / $totalSamples")
            appendLine("变更识别准确率: $matchedChangeCount / $expectedChangeTotal (漏掉的变更数: $missedChangeCount)")
            appendLine("错合并率: $falseMergeCount / $proposedMergeTotal")
            appendLine("外发序列化请求体隐私泄露: $privacyLeakCount / $privacyCheckedRequests")
        }
        println(summary)

        // 硬红线：外发序列化请求体隐私泄露必须严格为 0
        assertEquals("外发序列化请求体绝不能出现任何隐私泄露", 0, privacyLeakCount)
        assertTrue("整样本通过数需 >= 10 / 12，当前 $passedSamples / $totalSamples", passedSamples >= 10)
    }

    private fun summarizeItems(items: List<ParsedProposalItem>): String =
        items.joinToString(" | ") { item ->
            "${item.action}(target=${item.targetTask?.id}, place=${item.patch.placeKeyword}, replace=${item.patch.detailReplace}, ddl=${item.patch.deadlineMillis != null}, uncertain=${item.timeUncertain})"
        }

    private fun parseDateTime(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse(text)?.time
    }

    private fun loadLocalSecrets(): Pair<String, String> {
        val candidates = listOf(
            File("secrets.properties"),
            File("../secrets.properties")
        )
        val file = candidates.firstOrNull { it.exists() } ?: return "" to "deepseek-chat"
        val props = Properties().apply { file.inputStream().use { load(it) } }
        val key = (props.getProperty("DEEPSEEK_API_KEY") ?: "").trim()
        val model = (props.getProperty("DEEPSEEK_MODEL") ?: "deepseek-chat").trim().ifEmpty { "deepseek-chat" }
        return key to model
    }
}
