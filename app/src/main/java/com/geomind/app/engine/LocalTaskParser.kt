package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

/**
 * L1 纯本地离线解析引擎（0ms 响应、零流量、零 API 费用）
 * 覆盖：
 * 1. 快递取件码 / 换柜变更 / 超时收费预警
 * 2. 会员自动续费 / 账单防反薅提醒
 * 3. 典型校园调课、换教室、体测/面试换场地与相对时间解析（支持 Phase 1 纯离线验收与防旧消息覆盖验证）
 */
class LocalTaskParser(
    private val masker: PrivacyMasker = PrivacyMasker(),
    private val nowMillis: () -> Long = System::currentTimeMillis
) {

    fun parse(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        referenceTimestampMillis: Long? = messageTimestampMillis
    ): List<ParsedProposalItem> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val maskedBundle = masker.buildMaskedBundle(trimmed, activeTasks)
        val proposals = mutableListOf<ParsedProposalItem>()

        // 支持一段群消息按分号/换行拆分为多个子句，独立判定每条 item 的 action（修复单 action 缺陷）
        val clauses = CampusNotice.scopedClauses(trimmed, ::isCampusEvent)

        val parallel = clauses.size > 1 && clauses.count { AgendaBoundary.action(it.text) } > 1 &&
            !ChangeIntent.matches(trimmed) && !ChangeIntent.question(trimmed) &&
            !com.geomind.app.diagnostics.Scrubber.containsCredential(trimmed)
        for (segment in clauses) {
            val clause = segment.text
            if ((!ChangeIntent.matches(clause) && IntentSummary.irrelevant(clause)) || ChangeIntent.chat(clause) || CampusAgenda.notActionable(clause, segment.question)) continue
            val parsed = parseSingleClause(
                clause = clause,
                sourceApp = sourceApp,
                messageTimestampMillis = messageTimestampMillis,
                activeTasks = activeTasks,
                knownPlaces = knownPlaces,
                maskedPreview = maskedBundle.session.maskText(segment.evidence),
                referenceTimestampMillis = referenceTimestampMillis, dateContext = segment.dateContext
            ) ?: if (parallel) parseParallelInstruction(
                segment, maskedBundle.session.maskText(clause), sourceApp,
                messageTimestampMillis, referenceTimestampMillis
            ) else null
            if (parsed != null) {
                val item = when {
                    parsed.action == ProposalAction.CANCEL && ChangeIntent.question(trimmed) ->
                        parsed.copy(action = ProposalAction.NEEDS_REVIEW, changeSummary = "疑问句不是取消指令，请核对原安排")
                    parsed.action == ProposalAction.CREATE && ChangeIntent.matches(clause) &&
                        parsed.patch.category in listOf(TaskCategory.BILL, TaskCategory.DELIVERY) ->
                        parsed.copy(action = ProposalAction.NEEDS_REVIEW,
                            patch = TaskPatch(deadlineMillis = parsed.patch.deadlineMillis, placeKeyword = parsed.patch.placeKeyword),
                            candidates = activeTasks.filter { !it.isCompleted && it.category == parsed.patch.category },
                            pendingAction = ProposalAction.UPDATE, changeSummary = "变更通知未匹配原事项，请手动关联或忽略")
                    parsed.patch.category in listOf(TaskCategory.BILL, TaskCategory.DELIVERY) -> parsed
                    parsed.action == ProposalAction.CREATE && ChangeIntent.decision(parsed) == RouteDecision.NEED_CLOUD ->
                        parsed.copy(action = ProposalAction.NEEDS_REVIEW,
                            patch = if (ChangeIntent.matches(clause)) parsed.patch.copy(title = null) else parsed.patch,
                            pendingAction = ProposalAction.UPDATE.takeIf { ChangeIntent.matches(clause) },
                            changeSummary = "请核对消息含义或手动关联已有事项")
                    else -> ChangeIntent.reconcile(parsed, activeTasks)
                }
                val past = item.patch.deadlineMillis?.let { it <= nowMillis() } == true
                val guarded = ChangeIntent.protectUnknownChange(item)
                proposals.add(guarded.copy(
                    timeUncertain = past || guarded.timeUncertain,
                    referenceTimestampMillis = referenceTimestampMillis, evidenceQuote = segment.evidence
                ))
            }
        }
        return proposals.distinctProposals()
    }

    fun parsePastedText(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>, knownPlaces: List<PlaceEntity>, referenceTimestampMillis: Long? = messageTimestampMillis
    ): List<ParsedProposalItem> = pastedSegments(rawText, messageTimestampMillis, referenceTimestampMillis).flatMap { (text, sent, reference) ->
        parse(text, sourceApp, sent, activeTasks, knownPlaces, reference).map { it.copy(sourceType = SourceType.SHARE_TEXT) }
    }.distinctProposals()

    internal data class Input(val text: String, val sent: Long?, val reference: Long?)

    internal fun pastedSegments(rawText: String, messageTimestampMillis: Long?, referenceTimestampMillis: Long? = messageTimestampMillis) =
        CampusNotice.pastedGroups(rawText, referenceTimestampMillis, nowMillis()).flatMap { group ->
        val zone = java.time.ZoneId.systemDefault()
        val date = (group.dayAnchor ?: referenceTimestampMillis)?.let {
            java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        } ?: java.time.Instant.ofEpochMilli(nowMillis()).atZone(zone).toLocalDate()
        val segments = OcrChatTextProcessor.cleanAndExtract(group.text.lines(), date, zone, preserveParagraphs = true)
        segments.map { segment ->
            val exact = segment.extractedMessageTimestampMillis ?: messageTimestampMillis.takeIf {
                group.dayAnchor == null && segment.detectedHeaderText == null
            }
            val reference = exact ?: segment.referenceTimestampMillis ?: group.dayAnchor ?: referenceTimestampMillis.takeIf {
                segment.detectedHeaderText == null
            }
            Input(segment.cleanedText, exact, reference)
        }
    }

    // The preview shares L1's boundaries; it does not alter the normal import flow.
    internal fun clausesForPasteExperiment(segment: Input): List<String> =
        CampusNotice.clauses(segment.text.trim(), ::isCampusEvent)

    private fun parseSingleClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String,
        referenceTimestampMillis: Long?,
        dateContext: String?
    ): ParsedProposalItem? {
        // 规则 1：快递取件 / 换柜 / 超时收费预警
        if (DELIVERY_HINT.containsMatchIn(clause)) {
            return parseDeliveryClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview, referenceTimestampMillis)
        }

        // 规则 2：会员自动续费 / 账单防反薅
        parseBillClause(clause, sourceApp, messageTimestampMillis, maskedPreview, referenceTimestampMillis)
            ?.let { return it }

        if (!ChangeIntent.matches(clause)) parseRequestedAction(clause, sourceApp, messageTimestampMillis, knownPlaces, maskedPreview, referenceTimestampMillis)
            ?.let { return it }

        // 规则 3：校园调课 / 换教室 / 体测面试换场地 / 作业延期与补充要求
        if (isCampusEvent(clause) || ChangeIntent.matches(clause)) {
            return parseCampusEventClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview,
                referenceTimestampMillis = referenceTimestampMillis, nowMillis = nowMillis(), dateContext = dateContext)
        }

        return null
    }

    private fun isCampusEvent(clause: String): Boolean =
        !CampusNotice.isSupplement(clause) &&
            (CAMPUS_EVENT_HINT.containsMatchIn(clause) || MessageTime.change.containsMatchIn(clause) ||
                CampusNotice.startsEvent(clause))

    fun selectCandidate(item: ParsedProposalItem, task: TaskEntity, places: List<PlaceEntity>): ParsedProposalItem {
        if (item.isRestorationNotice) {
            if (task !in item.candidates || !CancelledSessionRestore.eligible(task, nowMillis())) return item
            return item.copy(targetTask = task, changeSummary = "请核对选中的原场次")
        }
        require(!task.isCompleted && (task in item.candidates || item.pendingAction != null))
        item.pendingAction?.let { intended ->
            val patch = if (intended == ProposalAction.UPDATE && item.routeLayer == HybridTaskParseRouter.ROUTE_LAYER_L1 &&
                item.patch.deadlineMillis != null) {
                item.patch.copy(deadlineMillis = MessageTime.onOriginalDay(item.evidenceQuote, item.referenceTimestampMillis,
                    task.deadlineMillis) ?: item.patch.deadlineMillis)
            } else item.patch
            val keepTime = task.deadlineMillis != null && item.isPlaceOnlyChange()
            val unclear = item.timeUncertain && intended == ProposalAction.UPDATE && !keepTime
            val noFields = intended == ProposalAction.UPDATE && patch == TaskPatch()
            val linked = item.copy(targetTask = task, patch = patch, candidates = emptyList(), pendingAction = null,
                action = if (unclear || noFields) ProposalAction.NEEDS_REVIEW else intended,
                changeSummary = when {
                    intended == ProposalAction.CANCEL -> "确认取消「" + task.title + "」并撤销提醒"
                    keepTime && item.timeUncertain -> "时间待核对，默认沿用原事项时间"
                    unclear -> item.changeSummary?.takeIf { "年份" in it } ?: "请核对新的日期和时间"
                    noFields -> "未识别具体变更，请按原文手动修改"
                    else -> "请核对「" + task.title + "」的变更"
                })
            return TaskUpdateEngine.reviewProposal(linked, task)
        }
        val result = if (task.category == TaskCategory.DELIVERY) {
            parseDeliveryClause(item.evidenceQuote, item.sourceApp, item.sourceTimestampMillis, listOf(task), places,
                item.maskedPreview, item.referenceTimestampMillis)
        } else {
            parseCampusEventClause(item.evidenceQuote, item.sourceApp, item.sourceTimestampMillis, listOf(task), places,
                item.maskedPreview, task, item.referenceTimestampMillis, nowMillis = nowMillis())
        }
        return result.copy(
            sourceType = item.sourceType,
            notificationPackage = item.notificationPackage,
            notificationTitle = item.notificationTitle,
            notificationConversationKey = item.notificationConversationKey,
            notificationBody = item.notificationBody,
            referenceTimestampMillis = item.referenceTimestampMillis,
            operationId = item.operationId,
            importSessionId = item.importSessionId
        )
    }

    internal fun recheckCampusCreation(
        item: ParsedProposalItem, activeTasks: List<TaskEntity>, knownPlaces: List<PlaceEntity>
    ): ParsedProposalItem? {
        val incoming = item.patch
        if (incoming.category == TaskCategory.DELIVERY || incoming.category == TaskCategory.BILL) return null
        val reconciled = ChangeIntent.reconcile(item, activeTasks)
        if (reconciled !== item) return reconciled
        val name = incoming.title?.let(CampusNotice::specificName) ?: return null
        // 查询与用户确认之间，上一条通知可能刚写进清单。重新提议差异，由用户确认。
        val latestClause = item.evidenceQuote.substringAfterLast('；')
        val existing = activeTasks.filter { task ->
            !task.isCompleted && task.category != TaskCategory.DELIVERY && task.category != TaskCategory.BILL &&
                taskEventName(task, knownPlaces) == name &&
                (incoming.deadlineMillis != null && task.deadlineMillis == incoming.deadlineMillis ||
                    MessageTime.change.containsMatchIn(latestClause))
        }
        if (existing.isEmpty()) return null
        val target = existing.singleOrNull() ?: return item.copy(action = ProposalAction.NEEDS_REVIEW,
            patch = TaskPatch(), changeSummary = "已有多个同名事项，请核对对应场次")
        val patch = TaskPatch(
            deadlineMillis = incoming.deadlineMillis?.takeUnless { it == target.deadlineMillis },
            placeKeyword = incoming.placeKeyword?.takeUnless { ClassroomNumber.same(it, target.placeKeyword) },
            detailAppend = incoming.detailAppend?.takeUnless { it.isBlank() || it in target.detail }
        )
        val updated = item.copy(action = if (patch == TaskPatch()) ProposalAction.DUPLICATE else ProposalAction.UPDATE,
            targetTask = target, patch = patch, changeSummary = "已找到同一事项，请核对变更")
        return TaskUpdateEngine.reviewProposal(updated, target)
    }

}
