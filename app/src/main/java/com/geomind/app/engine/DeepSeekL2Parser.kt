package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class CloudPermission(
    private val allowed: () -> Boolean,
    val waitsForPermit: Boolean = true,
    val onSend: () -> Unit
) : () -> Boolean {
    override fun invoke() = allowed()
}

data class DeepSeekConfig(
    val apiKey: String,
    val model: String = DEFAULT_MODEL,
    val endpointUrl: String = DEFAULT_ENDPOINT,
    val timeoutSeconds: Long = 20L
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank()

    companion object {
        const val DEFAULT_MODEL = "deepseek-flash"
        const val DEFAULT_ENDPOINT = "https://api.deepseek.com/chat/completions"
    }
}

/**
 * DeepSeek L2 语义解析器（严格遵守 DESIGN.md v2.3 第 5 节协议）：
 * 1. 仅发送脱敏消息，候选集保留在本机，线上协议中的 candidate_tasks 始终为空数组；
 * 2. 逐条 Item 增量 Patch：一条消息可拆多条 CREATE/UPDATE/CANCEL/NEEDS_REVIEW，UPDATE 仅填明确改动字段；
 * 3. detail_replace 局部替换旧取件码保柜号，detail_append 用于追加要求；
 * 4. 截图时间与消息时间解耦：messageTimestampMillis == null 时传 null，禁止臆测相对时间；
 * 5. 本地三道硬防错守卫：强制 STALE_SOURCE 单调时间拦截、未知时间兜底、无效目标保护。
 */
class DeepSeekL2Parser(
    private val config: DeepSeekConfig,
    private val masker: PrivacyMasker = PrivacyMasker(),
    private val client: OkHttpClient = defaultHttpClient(config.timeoutSeconds),
    private val accessToken: suspend () -> String = { config.apiKey }
) {

    @Throws(IOException::class)
    suspend fun parse(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        allowRequest: () -> Boolean = { true }
    ): List<ParsedProposalItem> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()
        // 获取中转令牌和解析 HTTP 请求共用总时限，调用方主动取消仍向上传播。
        return withTimeoutOrNull(TimeUnit.SECONDS.toMillis(config.timeoutSeconds)) {
            parseWithinDeadline(trimmed, sourceApp, messageTimestampMillis, activeTasks, allowRequest)
        } ?: throw IOException("云解析总时限已到")
    }

    private suspend fun parseWithinDeadline(
        trimmed: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        allowRequest: () -> Boolean
    ): List<ParsedProposalItem> {

        val bundle = masker.buildMaskedBundle(trimmed, activeTasks)
        val requestJson = buildChatCompletionsRequestBody(
            bundle = bundle,
            sourceApp = sourceApp,
            messageTimestampMillis = messageTimestampMillis
        )

        currentCoroutineContext().ensureActive()
        if (!allowRequest()) throw IOException("云解析授权已关闭")
        val requestBytes = requestJson.toString().toByteArray(Charsets.UTF_8)
        if (requestBytes.size > MAX_REQUEST_BYTES) throw IOException("云解析请求过大")
        // Background notifications can wait within the existing total deadline.
        // Foreground imports keep the immediate offline fallback when the relay is busy.
        if ((allowRequest as? CloudPermission)?.waitsForPermit == true) {
            cloudCalls.acquire()
        } else if (!cloudCalls.tryAcquire()) throw IOException("已有云解析正在进行")

        val responseBodyText = try {
            currentCoroutineContext().ensureActive()
            if (!allowRequest()) throw IOException("云解析授权已撤销")
            val token = accessToken()
            if (token.isBlank()) throw IOException("云解析访问令牌未配置")
            val body = requestBytes.toRequestBody(JSON_MEDIA_TYPE)
            // Recheck again at the payload write boundary, not just during route/connection setup.
            val guardedBody = object : RequestBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun writeTo(sink: BufferedSink) {
                    if (!allowRequest()) throw IOException("云解析授权已撤销")
                    (allowRequest as? CloudPermission)?.onSend?.invoke()
                    body.writeTo(sink)
                }
            }
            val request = Request.Builder()
                .url(config.endpointUrl)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .post(guardedBody)
                .build()

            currentCoroutineContext().ensureActive()
            if (!allowRequest()) throw IOException("云解析授权已关闭")
            // OkHttp 排队和建连期间可能撤权，在真正发送每次网络请求前再核对。
            val guarded = client.newBuilder().addNetworkInterceptor { chain ->
                if (!allowRequest()) throw IOException("云解析授权已撤销")
                chain.proceed(chain.request())
            }.build()
            guarded.newCall(request).awaitBody()
        } finally {
            cloudCalls.release()
        }
        currentCoroutineContext().ensureActive()
        if (!allowRequest()) throw IOException("云解析授权已关闭")

        val contentJson = extractAssistantContentJson(responseBodyText)
        return parseModelItems(
            contentJson = contentJson,
            bundle = bundle,
            sourceApp = sourceApp,
            messageTimestampMillis = messageTimestampMillis
        )
    }

    private suspend fun Call.awaitBody(): String =
        awaitBoundedBody(MAX_RESPONSE_BYTES) { IOException("DeepSeek HTTP $it") }

    internal fun buildChatCompletionsRequestBody(
        bundle: PrivacyMasker.MaskedRequestBundle,
        sourceApp: String,
        messageTimestampMillis: Long?
    ): JSONObject {
        val userPayload = JSONObject().apply {
            put("source_app", sourceCategory(sourceApp))
            if (messageTimestampMillis != null) {
                put("message_time", formatDateTimeWithWeekday(messageTimestampMillis))
            } else {
                put("message_time", JSONObject.NULL)
            }

            // 兼容现有中转协议，候选只在本机匹配。
            put("candidate_tasks", JSONArray())
            put("masked_text", bundle.maskedText)
        }

        val messages = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("role", "system")
                    put("content", SYSTEM_PROMPT)
                }
            )
            put(
                JSONObject().apply {
                    put("role", "user")
                    put("content", userPayload.toString())
                }
            )
        }

        return JSONObject().apply {
            put("model", config.model)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", messages)
        }
    }

    private fun sourceCategory(label: String): String = when (label.substringBefore('·').trim()) {
        "QQ", "TIM", "微信", "钉钉" -> "SOCIAL_GROUP"
        "短信", "系统短信", "菜鸟驿站", "丰巢快递柜" -> "DELIVERY_SMS"
        "学习通", "雨课堂" -> "CAMPUS_APP"
        "支付宝" -> "BILL_APP"
        else -> "IMPORTED"
    }

    private fun extractAssistantContentJson(responseBodyText: String): JSONObject {
        val root = JSONObject(responseBodyText)
        val choices = root.optJSONArray("choices")
            ?: throw IOException("DeepSeek 响应缺少 choices 字段")
        if (choices.length() == 0) {
            throw IOException("DeepSeek 响应 choices 为空")
        }
        val content = choices.getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        return JSONObject(content)
    }

    private fun parseModelItems(
        contentJson: JSONObject,
        bundle: PrivacyMasker.MaskedRequestBundle,
        sourceApp: String,
        messageTimestampMillis: Long?
    ): List<ParsedProposalItem> {
        val itemsArr = contentJson.optJSONArray("items") ?: throw IOException("云解析返回缺少事项列表")
        if (itemsArr.length() > MAX_ITEMS) throw IOException("云解析返回事项过多")
        val session = bundle.session
        val results = mutableListOf<ParsedProposalItem>()

        for (i in 0 until itemsArr.length()) {
            val obj = itemsArr.optJSONObject(i) ?: throw IOException("云解析返回事项格式无效")
            val rawAction = obj.boundedString("action", 16)?.uppercase(Locale.ROOT)
            val parsedAction = when (rawAction) {
                "CREATE" -> ProposalAction.CREATE
                "UPDATE" -> ProposalAction.UPDATE
                "CANCEL" -> ProposalAction.CANCEL
                "NEEDS_REVIEW" -> ProposalAction.NEEDS_REVIEW
                "DUPLICATE" -> ProposalAction.DUPLICATE
                else -> ProposalAction.IGNORE
            }
            if (parsedAction == ProposalAction.IGNORE) continue

            val subject = session.restoreNullable(obj.boundedString("subject", 120))
            val preserve = obj.boundedString("keep", 200).orEmpty()

            val rawQuote = obj.boundedString("evidence_quote", 1200)
                ?: throw IOException("云解析返回缺少原文证据")
            if (rawQuote !in bundle.maskedText) throw IOException("云解析返回的证据不在本次输入中")
            val restoredQuote = session.restore(rawQuote)
            val maskedPreview = rawQuote
            // 兼容旧评测响应，但不采信模型提供的目标 ID。
            val targetTask = bundle.candidates.singleOrNull()?.let { session.resolveTask(it.tempId) }
                .takeUnless { parsedAction == ProposalAction.CREATE }

            // 防错守卫 2：时间戳单调保护（仅当新消息具有可信发送时间且早于已确认版本时强制拦截为 STALE_SOURCE）
            if (targetTask != null &&
                messageTimestampMillis != null &&
                messageTimestampMillis < targetTask.sourceTimestampMillis
            ) {
                results.add(
                    ParsedProposalItem(
                        action = ProposalAction.STALE_SOURCE,
                        targetTask = targetTask,
                        patch = TaskPatch(),
                        timeUncertain = false,
                        changeSummary = "检测到旧时间戳消息（早于当前已确认版本），已自动拦截防止倒覆盖",
                        evidenceQuote = restoredQuote,
                        sourceApp = sourceApp,
                        sourceTimestampMillis = messageTimestampMillis,
                        routeLayer = ROUTE_LAYER_L2,
                        maskedPreview = maskedPreview
                    )
                )
                continue
            }

            val patchObj = obj.optJSONObject("patch") ?: if (parsedAction == ProposalAction.CANCEL ||
                parsedAction == ProposalAction.NEEDS_REVIEW) JSONObject() else throw IOException("云解析返回缺少变更字段")
            val title = session.restoreNullable(patchObj.boundedString("title", 120))
            val detailAppend = session.restoreNullable(patchObj.boundedString("detail_append", 1000))
            val detailReplace = session.restoreNullable(patchObj.boundedString("detail_replace", 1000))
            val placeKeyword = session.restoreNullable(patchObj.boundedString("place_keyword", 120))
            val category = patchObj.boundedString("category", 24)?.let { catName ->
                runCatching { TaskCategory.valueOf(catName.uppercase(Locale.ROOT)) }.getOrNull()
            }

            val deadlineStr = patchObj.boundedString("deadline", 32)
            var deadlineMillis = parseDateTimeMillis(deadlineStr)
            var timeUncertain = obj.optBoolean("time_uncertain", false)

            // 防错守卫 3：消息发送时间未知时，若原文仅含相对日期（不含明确年月日/月日），禁止采信模型臆测的日期
            if (messageTimestampMillis == null) {
                // 模型不决定缺失年份，也不能把非法月日修正为另一天。
                val timeText = CampusNotice.timeText(restoredQuote)
                if (MessageTime.yearless(timeText)) {
                    deadlineMillis = MessageTime.schedule(timeText, null)?.start
                    timeUncertain = true
                } else if (MessageTime.hinted(timeText) || deadlineMillis != null) {
                    deadlineMillis = MessageTime.schedule(timeText, null)?.start
                    timeUncertain = timeUncertain || deadlineMillis == null
                }
            }

            val changeSummary = session.restoreNullable(obj.boundedString("reason", 280) ?: obj.boundedString("change_summary", 280))
            val keepPlace = "地点" in preserve || "地点不变" in restoredQuote
            if ("时间" in preserve || "时间不变" in restoredQuote) {
                deadlineMillis = null
                timeUncertain = false
            }

            val finalAction = if (parsedAction == ProposalAction.UPDATE &&
                title == null &&
                detailAppend == null &&
                detailReplace == null &&
                deadlineMillis == null &&
                placeKeyword == null
            ) {
                ProposalAction.DUPLICATE
            } else {
                parsedAction
            }

            results.add(
                ParsedProposalItem(
                    action = finalAction,
                    subject = subject?.takeIf { it in restoredQuote },
                    targetTask = targetTask,
                    patch = TaskPatch(
                        title = title,
                        detailAppend = detailAppend,
                        detailReplace = detailReplace,
                        category = category,
                        deadlineMillis = deadlineMillis,
                        placeKeyword = placeKeyword.takeUnless { keepPlace }
                    ),
                    timeUncertain = timeUncertain,
                    changeSummary = changeSummary,
                    evidenceQuote = restoredQuote,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    routeLayer = ROUTE_LAYER_L2,
                    maskedPreview = maskedPreview
                )
            )
        }
        return results
    }

    private fun JSONObject.boundedString(key: String, maxLength: Int): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key) as? String ?: throw IOException("云解析返回字段格式无效")
        if (value.length > maxLength) throw IOException("云解析返回字段过长")
        val v = value.trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) null else v
    }

    private fun formatDateTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(millis))

    private fun formatDateTimeWithWeekday(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm (EEE)", Locale.CHINA).format(Date(millis))

    private fun parseDateTimeMillis(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val patterns = listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm:ss")
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.CHINA).apply { isLenient = false }.parse(text.trim())?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    companion object {
        const val ROUTE_LAYER_L2 = "L2_DEEPSEEK"
        private val cloudCalls = Semaphore(1)
        private const val MAX_REQUEST_BYTES = 32 * 1024
        private const val MAX_RESPONSE_BYTES = 128L * 1024
        private const val MAX_ITEMS = 12
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(timeoutSeconds: Long = 20L): OkHttpClient =
            OkHttpClient.Builder()
                .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

        private val SYSTEM_PROMPT = """
只提取脱敏消息明确表达的事项与变化，返回 {"items":[...]}。关联已有事项由设备完成。
1. 按事项拆分。新安排 CREATE，改期、换地点、补充或局部取消 UPDATE，明确整项取消 CANCEL。
2. 问句、否定、不确定或取消范围有歧义时 NEEDS_REVIEW。subject 只摘取原文中的事项名称，未知为 null。
3. 【增量 Patch，保留未提及字段】当 action 为 UPDATE 时，patch 中只填写本次消息明确改动的字段；本次消息未提及或声明“照常/不变”的字段一律返回 null，绝不覆写原值。place_keyword 尽量保留完整教室/房间号（如“学生活动中心205”“实验楼B301”），不要截断房间号。
4. 【detail_replace 与 detail_append 区分】
   - 换柜/改取件码等需要替换旧值的场景，把新值放入 detail_replace（例如 "取件码：<CODE_2>"），不要把旧码拼在后面；
   - 新增携带物品/补充要求/超时预警等追加信息，放入 detail_append（例如 "必带校园卡"、"超时收费预警"）。
5. 【严格保留脱敏占位符】输入中的 <PHONE_1>、<CODE_1>、<ID_1> 等脱敏占位符必须原样保留在输出对应字段中，不要改写或猜测真实值。
6. 【时间锚定与未知时间兜底】
   - 若 message_time 非 null 且原文有具体钟点（如“明天上午9点”→次日 09:00、“明天下午3点半”→次日 15:30、“明天晚上10点”→次日 22:00），严格以 message_time 为基准计算并输出 deadline 格式 "yyyy-MM-dd HH:mm"；
   - 仅当原文没有具体钟点（如只说“明天上午”“这周末”），或 message_time 为 null（消息发送时间未知）且原文只有相对日期时，绝不瞎编时刻：deadline 必须返回 null，且 time_uncertain 设为 true。
7. 【分类枚举】CREATE 时 category 仅限：CLASS_VENUE（调课/教室/实验楼）、DELIVERY（快递/驿站/丰巢）、STUDY（作业/报告/考试DDL）、BILL（会员自动续费/账单）、LIFE（体测/面试/班会/讲座/日常）。
8. 【闲聊过滤】纯闲聊、表情、无行动项的通知返回 {"items": []}。

每条 item 的固定 JSON 结构：
{
  "action": "CREATE | UPDATE | CANCEL | NEEDS_REVIEW | IGNORE",
  "subject": "原文主题或 null",
  "keep": "保留字段说明或 null",
  "patch": {
    "title": "字符串或 null",
    "detail_append": "字符串或 null",
    "detail_replace": "字符串或 null",
    "category": "CLASS_VENUE | DELIVERY | STUDY | BILL | LIFE 或 null",
    "deadline": "yyyy-MM-dd HH:mm 或 null",
    "place_keyword": "字符串或 null"
  },
  "time_uncertain": false,
  "reason": "简短变更依据或 null",
  "evidence_quote": "触发该条目的原文片段（保留占位符）"
}
""".trimIndent()
    }
}

internal suspend fun Call.awaitBoundedBody(
    limit: Long,
    httpError: (Int) -> IOException
): String = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val body = try {
                response.use {
                    if (!continuation.isActive) return
                    if (!it.isSuccessful) throw httpError(it.code)
                    it.peekBody(limit + 1).use { preview ->
                        if (preview.contentLength() > limit) throw IOException("云解析响应过大")
                        preview.string()
                    }
                }
            } catch (e: IOException) {
                continuation.resumeWithException(e)
                return
            }
            continuation.resume(body)
        }
    })
}
