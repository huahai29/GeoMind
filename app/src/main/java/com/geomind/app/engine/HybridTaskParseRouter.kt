package com.geomind.app.engine

import com.geomind.app.diagnostics.Step
import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Metric
import com.geomind.app.performance.Outcome
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import java.util.concurrent.CancellationException

data class HybridParseResult(
    val proposals: List<ParsedProposalItem>,
    val routeLayer: String,
    val fallbackReason: String? = null
)

/**
 * 端云分层解析路由器（反“AI 套壳”核心架构）：
 * - L1 优先（0ms 纯本地离线）：单句标准新取件码短信 / 标准自动续费预警，且不涉及多事项拆分或已有事项变更消歧；
 * - L2 语义解析（全请求脱敏 DeepSeek）：多子句通知、口语群聊、调课/换教室/换柜变更、相似课程消歧、L1 未命中；
 * - 离线/异常兜底：未配置 API Key 或网络失败时，无感降级回 L1 本地结果。
 */
class HybridTaskParseRouter(
    private val localParser: LocalTaskParser = LocalTaskParser(),
    private val l2Parser: DeepSeekL2Parser? = null
) {

    suspend fun parse(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        cloudBody: String = rawText,
        referenceTimestampMillis: Long? = messageTimestampMillis,
        allowCloud: () -> Boolean = { true }
    ): HybridParseResult = parseTraced(rawText, sourceApp, messageTimestampMillis, activeTasks,
        knownPlaces, cloudBody, referenceTimestampMillis, null, allowCloud = allowCloud)


    internal suspend fun parseTraced(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        cloudBody: String = rawText,
        referenceTimestampMillis: Long? = messageTimestampMillis,
        probe: ((Step, Int) -> Unit)?,
        assist: PortableIntentClassifier? = null,
        polish: Boolean = false,
        allowCloud: () -> Boolean = { true }
    ): HybridParseResult {
        probe?.invoke(Step.MODEL_ENABLED, if (assist != null) 1 else 0)
        probe?.invoke(Step.CLOUD_AVAILABLE, if (l2Parser != null) 1 else 0)
        val trimmed = rawText.trim()
        CancelledSessionRestore.notice(trimmed, sourceApp, messageTimestampMillis)?.let {
            return HybridParseResult(listOf(it), ROUTE_LAYER_L1)
        }
        if (trimmed.isEmpty() || ChangeIntent.chat(trimmed)) {
            probe?.invoke(Step.FILTERED, 0)
            return HybridParseResult(emptyList(), ROUTE_LAYER_L1)
        }

        val rules = Diagnostics.measure(Metric.LOCAL, { if (it.isEmpty()) Outcome.EMPTY else Outcome.OK }) {
            localParser.parse(
                rawText = trimmed,
                sourceApp = sourceApp,
                messageTimestampMillis = messageTimestampMillis,
                activeTasks = activeTasks,
                knownPlaces = knownPlaces,
                referenceTimestampMillis = referenceTimestampMillis
            )
        }

        probe?.invoke(Step.L1, rules.size)
        val localProposals = if (assist == null) rules else (rules + assistedItems(
            assist, trimmed, sourceApp, messageTimestampMillis, referenceTimestampMillis,
            rules, activeTasks, knownPlaces, probe)).sortedBy { item ->
            trimmed.indexOf(item.evidenceQuote).takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
        // 简单固定格式且无多事项/无变更消歧时，直接 0ms L1 离线直出，绝不滥用大模型
        if (shouldStayOnL1(trimmed, localProposals)) {
            probe?.invoke(Step.LOCAL_SHORTCUT, localProposals.size)
            return HybridParseResult(localProposals, ROUTE_LAYER_L1)
        }

        // 复杂口语/多事项/疑似变更 -> 尝试走全请求脱敏 L2 DeepSeek
        val polishable = localProposals.filter { polish && it.targetTask == null &&
            it.pendingAction == null && it.action in listOf(ProposalAction.CREATE, ProposalAction.NEEDS_REVIEW) &&
            (it.patch.title == "校园通知" || (it.routeLayer == ASSIST_LAYER && it.patch.title.orEmpty().length > 16)) &&
            !ChangeIntent.matches(it.evidenceQuote) && !PRIVATE_CONTEXT.containsMatchIn(it.evidenceQuote) &&
            !com.geomind.app.diagnostics.Scrubber.containsCredential(it.evidenceQuote) }
        val cloudInput = l2Parser?.let { selectCloudInput(cloudBody, localProposals - polishable.toSet()) }
        val review = if (l2Parser != null && PRIVATE_CONTEXT.containsMatchIn(cloudBody)) {
            "含隐私信息的片段仅在本机核对"
        } else null
        if (l2Parser != null && !cloudInput.isNullOrEmpty() && allowCloud()) {
            probe?.invoke(Step.CLOUD_ROUTE, 1) // route selected; not evidence of a sent network request
            return try {
                val l2Proposals = Diagnostics.measure(Metric.CLOUD, { if (it.isEmpty()) Outcome.EMPTY else Outcome.OK }) {
                    l2Parser.parse(
                        rawText = cloudInput,
                        sourceApp = sourceApp,
                        messageTimestampMillis = messageTimestampMillis,
                        activeTasks = emptyList(),
                        allowRequest = allowCloud
                    )
                }
                probe?.invoke(Step.CLOUD_RESULT, l2Proposals.size)
                if (!allowCloud()) { probe?.invoke(Step.REVOKED, 0); return HybridParseResult(localProposals, ROUTE_LAYER_L1) }
                val pending = localProposals.toMutableList()
                for (cloud in l2Proposals) {
                    val quote = cloud.evidenceQuote.trim()
                    val source = cloudInput.lineSequence().singleOrNull { quote.isNotEmpty() && quote in it } ?: continue
                    val original = polishable.singleOrNull { it.evidenceQuote.trim() == source }
                    if (original != null) {
                        val title = cloud.patch.title?.trim().orEmpty()
                        val pos = pending.indexOf(original)
                        if (pos >= 0 && cloud.action == ProposalAction.CREATE && title.length in 2..20 &&
                            title != "校园通知" && title != original.patch.title &&
                            title.all { it.isLetterOrDigit() || it == ' ' } &&
                            title in source &&
                            !ChangeIntent.matches(title)) {
                            pending[pos] = original.copy(patch = original.patch.copy(title = title),
                                routeLayer = original.routeLayer + "+L2_TITLE")
                            probe?.invoke(Step.TITLE_POLISHED, 1)
                        }
                        continue
                    }
                    val index = pending.indexOfFirst { quote in it.evidenceQuote || it.evidenceQuote in source }
                    val local = pending.getOrNull(index)
                    if (local != null && (local.routeLayer.endsWith("+L2_TITLE") || local.routeLayer == ASSIST_LAYER || ChangeIntent.decision(local) != RouteDecision.NEED_CLOUD)) continue
                    if (ChangeIntent.question(cloudBody) && cloud.action == ProposalAction.CANCEL) continue
                    val scoped = cloud.copy(referenceTimestampMillis = referenceTimestampMillis)
                    val linked = ChangeIntent.protectUnknownChange(linkCloud(scoped, source, local, activeTasks))
                    if (index < 0) pending.add(linked) else pending[index] = linked
                }
                val combined = pending.distinctProposals()
                HybridParseResult(combined, if (combined.any { it.routeLayer == DeepSeekL2Parser.ROUTE_LAYER_L2 })
                    DeepSeekL2Parser.ROUTE_LAYER_L2 else ROUTE_LAYER_L1, fallbackReason = review)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val http = Regex("DeepSeek HTTP ([0-9]{3})").matchEntire(e.message.orEmpty())
                when {
                    http != null -> probe?.invoke(Step.CLOUD_HTTP, http.groupValues[1].toInt())
                    e is java.net.SocketTimeoutException || e.message == "云解析总时限已到" -> probe?.invoke(Step.CLOUD_TIMEOUT, 1)
                    e is java.io.IOException -> probe?.invoke(Step.CLOUD_IO, 1)
                    else -> probe?.invoke(Step.CLOUD_INVALID, 1)
                }
                probe?.invoke(Step.CLOUD_FALLBACK, localProposals.size)
                HybridParseResult(
                    proposals = localProposals,
                    routeLayer = ROUTE_LAYER_L1,
                    fallbackReason = "云解析不可用，已使用本地解析"
                )
            }
        }

        probe?.invoke(if (l2Parser != null && cloudInput.isNullOrEmpty()) Step.CLOUD_FILTERED else Step.NO_CLOUD_OR_NO_AUTH, 0)
        return HybridParseResult(
            proposals = localProposals,
            routeLayer = ROUTE_LAYER_L1,
            fallbackReason = review
        )
    }

    private fun linkCloud(
        cloud: ParsedProposalItem, source: String, local: ParsedProposalItem?, active: List<TaskEntity>
    ): ParsedProposalItem {
        if (cloud.action == ProposalAction.CREATE && !ChangeIntent.matches(source) && local?.pendingAction == null &&
            !cloud.patch.title.isNullOrBlank() && cloud.patch.title != "校园通知") {
            val guarded = if (cloud.timeUncertain && MessageTime.hinted(source)) cloud.copy(
                action = ProposalAction.NEEDS_REVIEW,
                changeSummary = cloud.patch.deadlineMillis?.let { MessageTime.reviewHint(it) }
                    ?: MessageTime.incompleteReview(source, cloud.referenceTimestampMillis)
            ) else cloud
            return ChangeIntent.reconcile(guarded, active)
        }
        val cancel = cloud.action == ProposalAction.CANCEL
        // 用完整片段检查否定/条件语气，避免模型只引用“取消”二字。
        if (cloud.action == ProposalAction.NEEDS_REVIEW || cloud.action == ProposalAction.DUPLICATE ||
            (cancel && (local?.pendingAction == ProposalAction.UPDATE || cloud.subject.isNullOrBlank() ||
                ChangeIntent.uncertainCancel(source) || ChangeIntent.reschedule(source) ||
                !Regex("""(?:取消|停课)(?:了|通知)?$""").containsMatchIn(source))) ||
            ("取消" in source && ChangeIntent.uncertainCancel(source))) {
            return local ?: cloud.copy(action = ProposalAction.NEEDS_REVIEW, patch = TaskPatch(),
                changeSummary = "请核对原安排及变更范围")
        }
        // 模型可能只引用了“取消”而漏掉“周日”；原场次以本地完整片段为准。
        val original = if (cancel) source else MessageTime.beforeChange(source)
        val reference = local?.referenceTimestampMillis ?: cloud.referenceTimestampMillis
        val old = local?.patch
        val patch = if (cancel) TaskPatch() else cloud.patch.copy(
            title = null, category = null,
            detailReplace = cloud.patch.detailReplace?.takeIf { PickupCodes.read(it) != null && PickupCodes.read(it) == PickupCodes.read(source) },
            // 模型可能把原场次时间或下一句的时间当成本句的新安排。
            deadlineMillis = if ("时间不变" in source || local?.isPlaceOnlyChange() == true) null
                else old?.deadlineMillis ?: cloud.patch.deadlineMillis,
            placeKeyword = if ("地点不变" in source) null else old?.placeKeyword ?: cloud.patch.placeKeyword,
            detailAppend = mergedRequirements(old?.detailAppend, cloud.patch.detailAppend))
        val matches = active.filter { !it.isCompleted && cloud.subject != null &&
            MessageTime.matchesOccurrence(original, reference, it.deadlineMillis) &&
            ChangeIntent.topic(it.title) == ChangeIntent.topic(cloud.subject) }
        val choices = matches.ifEmpty { local?.candidates.orEmpty() }
        val item = cloud.copy(action = ProposalAction.NEEDS_REVIEW, patch = patch, candidates = choices,
            evidenceQuote = source, referenceTimestampMillis = reference, subject = cloud.subject ?: local?.subject,
            timeUncertain = !cancel && (cloud.timeUncertain || local?.timeUncertain == true),
            pendingAction = if (cancel) ProposalAction.CANCEL else ProposalAction.UPDATE,
            changeSummary = if (cloud.timeUncertain && !cancel) MessageTime.reviewHint(patch.deadlineMillis)
                else "请在本机选择要变更的原事项")
        val target = local?.targetTask?.takeIf { MessageTime.matchesOccurrence(original, reference, it.deadlineMillis) }
            ?: matches.singleOrNull()
        return target?.let { localParser.selectCandidate(item, it, emptyList()) } ?: item
    }

    private fun selectCloudInput(body: String, localProposals: List<ParsedProposalItem>): String? {
        val localQuotes = localProposals.filter { it.patch.title == "校园通知" || it.routeLayer == ASSIST_LAYER || ChangeIntent.decision(it) != RouteDecision.NEED_CLOUD }.map { it.evidenceQuote.trim() }.filter { it.isNotEmpty() }
        val fragments = body.split(CLOUD_FRAGMENT_SEPARATOR).flatMap { raw ->
            if (PRIVATE_CONTEXT.containsMatchIn(raw)) return@flatMap emptyList()
            val parts = CampusNotice.scopedClauses(raw)
            if (parts.size > 1) parts.map { it.evidence } else listOf(raw.trim())
        }.filter { fragment ->
            fragment.length >= 4 && !ClauseScope.background(fragment) && !IntentSummary.irrelevant(fragment) && !ChangeIntent.chat(fragment) && !PRIVATE_CONTEXT.containsMatchIn(fragment) &&
                localQuotes.none { quote -> fragment in quote || quote in fragment }
        }
        if (fragments.size > 8) return null
        return fragments.joinToString("\n").takeIf { it.length <= 2400 }
    }

    internal fun shouldStayOnL1(rawText: String, localProposals: List<ParsedProposalItem>): Boolean {
        if (localProposals.size != 1) return false
        if (CampusNotice.clauses(rawText).size != 1) return false
        val only = localProposals.first()
        // 标准新建快递取件码 / 自动续费预警（不涉及变更/去重/复杂校园语境）直接走 L1 离线
        return only.action == ProposalAction.CREATE &&
            (only.patch.category == com.geomind.app.data.entity.TaskCategory.DELIVERY ||
                only.patch.category == com.geomind.app.data.entity.TaskCategory.BILL) &&
            !COMPLEX_CHANGE_WORDS.containsMatchIn(rawText)
    }

    companion object {
        const val ROUTE_LAYER_L1 = "L1_LOCAL"
        private val COMPLEX_CHANGE_WORDS = Regex("""改到|调到|改为|换到|转放|改放|转至|取消|延期|顺延|另外|顺便|还有""")
        private val CLOUD_FRAGMENT_SEPARATOR = Regex("""[\r\n；;。！？]+""")
        // 私人地址及联系人字段无法靠数字占位符完整脱敏，留在端侧。
        private val PRIVATE_CONTEXT = Regex(
            """宿舍|寝室|住址|地址|小区|公寓|门牌|收件人|联系人|群名|群聊|微信号|[Qq]{2}号|[@＠]|姓名[:：]|身份证|学号|验证码|密码|\p{sc=Han}{2,}(?:路|街|巷)\s*\d+号"""
        )
    }
}
