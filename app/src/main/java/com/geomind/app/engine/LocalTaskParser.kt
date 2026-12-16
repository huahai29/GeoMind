package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import java.util.UUID

enum class ProposalAction {
    CREATE,
    UPDATE,
    CANCEL,
    NEEDS_REVIEW,
    DUPLICATE,
    STALE_SOURCE, // 旧消息/旧截图时间戳早于已确认新安排，阻止倒覆盖
    IGNORE
}

/**
 * 增量 Patch 提议模型（严格遵循 DESIGN.md v2.1）：
 * - UPDATE 时仅改动本次消息明确提及的字段，未提及字段为 null，保留原值
 * - 携带原文证据 evidenceQuote 与 timeUncertain 标记，交由用户确认
 */
data class TaskPatch(
    val title: String? = null,
    val detailAppend: String? = null,
    val detailReplace: String? = null,
    val category: TaskCategory? = null,
    val deadlineMillis: Long? = null,
    val placeKeyword: String? = null,
    val placeId: Long? = null,
    val reminderOffsetMillis: Long? = null,
    val clear: Set<PatchField> = emptySet()
)

data class ParsedProposalItem(
    val action: ProposalAction,
    val targetTask: TaskEntity? = null,
    val patch: TaskPatch,
    val timeUncertain: Boolean = false,
    val changeSummary: String? = null,
    val evidenceQuote: String,
    val sourceApp: String,
    val sourceTimestampMillis: Long?,
    val routeLayer: String = "L1_LOCAL",
    val maskedPreview: String = "",
    val sourceType: SourceType = SourceType.SHARE_OCR,
    val candidates: List<TaskEntity> = emptyList(),
    val notificationPackage: String? = null,
    val notificationTitle: String = "",
    val notificationConversationKey: String? = null,
    val referenceTimestampMillis: Long? = sourceTimestampMillis,
    val operationId: String = UUID.randomUUID().toString(),
    val importSessionId: String? = null,
    val notificationBody: String? = null,
    val pendingAction: ProposalAction? = null,
    val subject: String? = null
)

internal val ParsedProposalItem.reviewSummary: String
    get() = changeSummary?.takeIf { it.isNotBlank() } ?: when (action) {
        ProposalAction.NEEDS_REVIEW -> "信息不完整，请对照原文核对时间、地点和对应事项。"
        ProposalAction.CANCEL -> "确认取消原事项并撤销提醒？"
        else -> "请核对原文与识别结果"
    }

internal val ParsedProposalItem.canChooseDeadline: Boolean
    get() = action == ProposalAction.NEEDS_REVIEW && timeUncertain && (targetTask != null || patch.title != null && patch.title != "校园通知" && pendingAction == null)

internal val ParsedProposalItem.canCreateDelivery: Boolean
    get() = action == ProposalAction.NEEDS_REVIEW && patch.category == TaskCategory.DELIVERY && patch.title != null

internal fun ParsedProposalItem.withReviewedDeadline(deadline: Long): ParsedProposalItem {
    require(canChooseDeadline)
    return copy(
        action = if (targetTask == null) ProposalAction.CREATE else ProposalAction.UPDATE,
        patch = patch.copy(deadlineMillis = deadline),
        candidates = emptyList(),
        timeUncertain = false,
        changeSummary = "已核对日期和时间"
    )
}

/**
 * L1 纯本地离线解析引擎（0ms 响应、零流量、零 API 费用）
 * 覆盖：
 * 1. 快递取件码 / 换柜变更 / 超时收费预警
 * 2. 会员自动续费 / 账单防反薅提醒
 * 3. 典型校园调课、换教室、体测/面试换场地与相对时间解析（支持 Phase 1 纯离线验收与防旧消息覆盖验证）
 */
class LocalTaskParser(
    private val masker: PrivacyMasker = PrivacyMasker()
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
        val clauses = CampusNotice.clauses(trimmed, ::isCampusEvent)

        for (clause in clauses) {
            if (ChangeIntent.chat(clause)) continue
            val parsed = parseSingleClause(
                clause = clause,
                sourceApp = sourceApp,
                messageTimestampMillis = messageTimestampMillis,
                activeTasks = activeTasks,
                knownPlaces = knownPlaces,
                maskedPreview = maskedBundle.session.maskText(clause),
                referenceTimestampMillis = referenceTimestampMillis
            )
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
                val past = item.patch.deadlineMillis?.let { it <= System.currentTimeMillis() } == true
                val guarded = ChangeIntent.protectUnknownChange(item)
                proposals.add(guarded.copy(
                    timeUncertain = past || guarded.timeUncertain,
                    referenceTimestampMillis = referenceTimestampMillis
                ))
            }
        }
        return proposals.distinctProposals()
    }

    fun parsePastedText(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>, knownPlaces: List<PlaceEntity>
    ): List<ParsedProposalItem> = pastedSegments(rawText, messageTimestampMillis).flatMap { (text, sent, reference) ->
        parse(text, sourceApp, sent, activeTasks, knownPlaces, reference).map { it.copy(sourceType = SourceType.SHARE_TEXT) }
    }.distinctProposals()

    internal data class Input(val text: String, val sent: Long?, val reference: Long?)

    internal fun pastedSegments(rawText: String, messageTimestampMillis: Long?) =
        CampusNotice.pastedGroups(rawText, messageTimestampMillis).flatMap { group ->
        val zone = java.time.ZoneId.systemDefault()
        val date = (group.dayAnchor ?: messageTimestampMillis)?.let {
            java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        } ?: java.time.LocalDate.now(zone)
        val segments = OcrChatTextProcessor.cleanAndExtract(group.text.lines(), date, zone)
        segments.map { segment ->
            val exact = segment.extractedMessageTimestampMillis ?: messageTimestampMillis.takeIf {
                group.dayAnchor == null && segment.detectedHeaderText == null
            }
            val reference = exact ?: segment.referenceTimestampMillis ?: group.dayAnchor
            Input(segment.cleanedText, exact, reference)
        }
    }

    private fun parseSingleClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String,
        referenceTimestampMillis: Long?
    ): ParsedProposalItem? {
        // 规则 1：快递取件 / 换柜 / 超时收费预警
        if (DELIVERY_HINT.containsMatchIn(clause)) {
            return parseDeliveryClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview, referenceTimestampMillis)
        }

        // 规则 2：会员自动续费 / 账单防反薅
        if (BILL_HINT.containsMatchIn(clause)) {
            return parseBillClause(clause, sourceApp, messageTimestampMillis, maskedPreview, referenceTimestampMillis)
        }

        if (!ChangeIntent.matches(clause)) parseRequestedAction(clause, sourceApp, messageTimestampMillis, knownPlaces, maskedPreview, referenceTimestampMillis)
            ?.let { return it }

        // 规则 3：校园调课 / 换教室 / 体测面试换场地 / 作业延期与补充要求
        if (isCampusEvent(clause) || ChangeIntent.matches(clause)) {
            return parseCampusEventClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview,
                referenceTimestampMillis = referenceTimestampMillis)
        }

        return null
    }

    private fun parseRequestedAction(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String,
        referenceTimestampMillis: Long?
    ): ParsedProposalItem? {
        val requests = RequestedCampusAction.findAll(clause)
        if (requests.isEmpty()) return null
        val request = requests.singleOrNull()
        if (request == null) return ParsedProposalItem(
            ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), timeUncertain = true,
            changeSummary = "同一段中有多个行动安排，请分开导入或核对原文",
            evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
        val place = request.venueText?.let { CampusNotice.place("地点：$it", knownPlaces) }
        // 行动没有日期时，不能拿另一个安排的日期来确认它。
        val reference = referenceTimestampMillis.takeUnless {
            request.prefixHasDate && !MessageTime.hasDateHint(request.timeText)
        }
        val schedule = MessageTime.schedule(request.timeText, reference)
        val checkYear = reference == null && MessageTime.yearless(request.timeText)
        val detail = listOfNotNull(
            schedule?.rangeText?.let { "活动时间：$it" },
            "地点不明确，请核对原文".takeIf { place?.uncertain == true }
        ).joinToString(" · ").ifBlank { null }
        return ParsedProposalItem(
            action = if (schedule == null || checkYear) ProposalAction.NEEDS_REVIEW else ProposalAction.CREATE,
            patch = TaskPatch(title = request.title, deadlineMillis = schedule?.start, placeKeyword = place?.name,
                detailAppend = detail, category = TaskCategory.LIFE),
            timeUncertain = schedule == null || checkYear,
            changeSummary = if (checkYear) MessageTime.reviewHint(schedule?.start)
                else "请对照原文选择行动的日期和时间".takeIf { schedule == null },
            evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun isCampusEvent(clause: String): Boolean =
        !CampusNotice.isSupplement(clause) &&
            (CAMPUS_EVENT_HINT.containsMatchIn(clause) || MessageTime.change.containsMatchIn(clause) ||
                CampusNotice.startsEvent(clause))

    private fun parseDeliveryClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String,
        referenceTimestampMillis: Long? = messageTimestampMillis
    ): ParsedProposalItem {
        val code = PickupCodes.readNotice(clause)
        val targetText = PARCEL_MOVE.find(clause)?.let { clause.substring(it.range.last + 1) } ?: clause
        val placeMatch = NUMBERED_LOCKER.find(targetText)?.value ?: matchKnownPlace(targetText, knownPlaces)
            ?: extractRawPlace(targetText) ?: NUMBERED_LOCKER.find(clause)?.value
            ?: matchKnownPlace(clause, knownPlaces) ?: extractRawPlace(clause)
        val isOverdueWarning = clause.contains("收费") || clause.contains("滞留") || clause.contains("超时")
        val isCabinetMoved = PARCEL_MOVE.containsMatchIn(clause) || PARCEL_CODE_CHANGE.containsMatchIn(clause)
        val warning = if (isOverdueWarning) OVERDUE_WINDOW.find(clause)?.value ?: "滞留/超时收费预警" else null
        val creation = TaskPatch(
            title = "${placeMatch.orEmpty()}取快递", category = TaskCategory.DELIVERY,
            detailAppend = listOfNotNull(code?.let { "取件码：$it" }, warning).joinToString(" · ").ifBlank { "收到新快递通知" },
            deadlineMillis = MessageTime.parse(clause, referenceTimestampMillis), placeKeyword = placeMatch
        )

        val packages = activeTasks.filter { it.category == TaskCategory.DELIVERY && !it.isCompleted }
        val oldCode = OLD_PARCEL_CODE.find(clause)?.let { PickupCodes.readNotice(it.value) }
        val exact = packages.filter { PickupCodes.read(it.detail)?.let { saved -> saved == code || saved == oldCode } == true }
        val candidates = when {
            exact.isNotEmpty() -> exact
            isCabinetMoved -> packages
            code == null && isOverdueWarning -> packages
            else -> emptyList()
        }
        val hasCreateDetails = code != null || isCabinetMoved && placeMatch != null
        val unresolved = candidates.isEmpty() && (isOverdueWarning || isCabinetMoved) &&
            (!hasCreateDetails || packages.isNotEmpty() && !isCabinetMoved)
        if (candidates.size > 1 || unresolved) {
            return ParsedProposalItem(
                ProposalAction.NEEDS_REVIEW, patch = if (hasCreateDetails) creation else TaskPatch(), candidates = candidates,
                changeSummary = if (candidates.isEmpty()) "没有找到相同取件码，可核对后新建" else "请选择要更新的包裹，或新建一张快递卡片",
                evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }
        val existing = candidates.singleOrNull()

        if (existing != null) {
            if (messageTimestampMillis != null && messageTimestampMillis < existing.sourceTimestampMillis) {
                return ParsedProposalItem(
                    action = ProposalAction.STALE_SOURCE,
                    targetTask = existing,
                    patch = TaskPatch(),
                    changeSummary = "该通知时间早于已确认版本，已阻止旧消息覆盖",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            if (code != null && !isOverdueWarning && !isCabinetMoved) {
                return ParsedProposalItem(
                    action = ProposalAction.DUPLICATE,
                    targetTask = existing,
                    patch = TaskPatch(),
                    changeSummary = "取件码 $code 已在清单中，自动合并去重",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            val detailAppend = warning?.takeUnless { it in existing.detail }
            val newCode = code?.takeIf { isCabinetMoved && it != PickupCodes.read(existing.detail) }

            val newPlace = if (isCabinetMoved && placeMatch != existing.placeKeyword) placeMatch else null
            val newTitle = newPlace?.takeIf { existing.title == "${existing.placeKeyword.orEmpty()}取快递" }
                ?.let { "${it}取快递" }
            val summary = buildList {
                if (newPlace != null) add("地点：${existing.placeKeyword ?: "原地点"} → $newPlace")
                if (newCode != null) add("已换取件码：$newCode")
                if (detailAppend != null) add(detailAppend)
            }.joinToString("；").ifBlank { "快递状态更新" }

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = existing,
                patch = TaskPatch(
                    title = newTitle,
                    detailAppend = detailAppend,
                    detailReplace = newCode?.let { "取件码：$it" },
                    placeKeyword = newPlace
                ),
                changeSummary = summary,
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = creation,
            timeUncertain = messageTimestampMillis == null,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun parseBillClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        maskedPreview: String,
        referenceTimestampMillis: Long?
    ): ParsedProposalItem {
        val amount = Regex("""(\d+(?:\.\d{1,2})?\s*元)""").find(clause)?.value
        val explicitDeadline = MessageTime.parse(clause, referenceTimestampMillis)
        val chargeDate = if (MessageTime.hinted(clause)) MessageTime.date(clause, referenceTimestampMillis) else null
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = "会员自动续费防反薅预警",
                detailAppend = listOfNotNull(
                    chargeDate?.let { "扣费日期：$it" },
                    amount?.let { "预计扣费：$it" },
                    "请核对是否需要提前关闭自动续费"
                ).joinToString(" · "),
                category = TaskCategory.BILL,
                deadlineMillis = explicitDeadline
            ),
            timeUncertain = explicitDeadline == null,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun parseCampusEventClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String,
        selected: TaskEntity? = null,
        referenceTimestampMillis: Long? = messageTimestampMillis
    ): ParsedProposalItem {
        val isChangeIntent = CHANGE_WORDS.containsMatchIn(clause) || ChangeIntent.matches(clause)
        val target = MessageTime.target(clause)
        val place = CampusNotice.place(target, knownPlaces)
        val parsedPlace = if ("地点不变" in clause || "地点照常" in clause) null
            else place.name ?: if (place.uncertain) null else extractTargetPlaceAfterChange(clause)
        val timeText = CampusNotice.timeText(clause)
        val schedule = MessageTime.schedule(timeText, referenceTimestampMillis)
        var parsedDeadline = schedule?.start.takeUnless { "时间不变" in clause }
        val carryNote = extractCarryItem(clause) ?: clause.substringAfter("补充", "")
            .trim('：', ':', '，', ' ').takeIf { it.isNotBlank() }
        val rangeNote = schedule?.rangeText?.let { "活动时间：$it" }
        val detail = listOfNotNull(carryNote, rangeNote).joinToString(" · ").ifBlank { null }
        val placeWarning = if (place.uncertain) "地点不明确，请核对原文" else null
        val cancellation = campusCancellation(clause).takeUnless { ChangeIntent.reschedule(clause) && "取消延期" !in clause }
        val subjectText = (cancellation?.subjectText ?: MessageTime.beforeChange(clause) ?: clause)
            .substringBefore("仍在").substringBefore("将在").substringBefore("在上课").substringBefore("原定在")
        val rawSubject = MessageTime.eventSubject(subjectText).replace(SUBJECT_CHANGE_FIELD, "")
        val subject = ChangeIntent.topic(rawSubject.substringBefore("补充"))
        val title = Regex("""(?:开|参加|召开)([\p{L}\d]{2,18}例会)""").find(clause)?.groupValues?.get(1)
            ?: if (subject.length >= 2 && MessageTime.beforeChange(clause) != null) rawSubject
            else CampusNotice.inferTitle(clause, rawSubject)
        // 预习报告、材料和作业可以只是课程通知里的要求。按事项名称判断类别。
        val category = CampusNotice.category(title)
        val occurrence = if (cancellation?.wholeTask == true) cancellation.subjectText else MessageTime.beforeChange(clause)
        val available = activeTasks.filter { !it.isCompleted && it.category != TaskCategory.BILL && it.category != TaskCategory.DELIVERY &&
            MessageTime.matchesOccurrence(occurrence, referenceTimestampMillis, it.deadlineMillis) }
        val unnamed = isChangeIntent && (subject.isBlank() || subject.startsWith("因为") ||
            subject.startsWith("由于") || clause.startsWith("取消原定安排") || clause.startsWith("取消集合环节") ||
            clause.startsWith("补充"))
        val possible = when {
            ChangeIntent.separateSession(clause) -> emptyList()
            clause.startsWith("取消集合环节") && PHOTO_CONTEXT.containsMatchIn(clause) ->
                available.filter { PHOTO_CONTEXT.containsMatchIn(it.title) }
            unnamed -> available
            else -> available.filter { task ->
                ChangeIntent.topic(taskEventName(task, knownPlaces)) == subject ||
                    EVENTS.any { it in task.title && it in subjectText } || task.title in subjectText
            }
        }
        val exact = possible.filter { subject.length >= 2 && subject !in GENERIC && ChangeIntent.topic(taskEventName(it, knownPlaces)) == subject }
        val matchedExisting = selected?.takeIf { it in available } ?:
            possible.singleOrNull()?.takeIf { unnamed && cancellation?.wholeTask != true } ?: exact.singleOrNull()

        if (matchedExisting != null && messageTimestampMillis != null && messageTimestampMillis < matchedExisting.sourceTimestampMillis) {
            return ParsedProposalItem(ProposalAction.STALE_SOURCE, matchedExisting, TaskPatch(),
                changeSummary = "消息早于当前已确认版本，已拦截变更", evidenceQuote = clause,
                sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis, maskedPreview = maskedPreview)
        }
        if (matchedExisting != null && isChangeIntent && parsedDeadline != null) {
            parsedDeadline = MessageTime.onOriginalDay(timeText, referenceTimestampMillis, matchedExisting.deadlineMillis)
                ?: parsedDeadline
        }
        if (matchedExisting?.deadlineMillis != null && parsedDeadline == null && "取消原定安排" in clause &&
            MessageTime.hasDateHint(target) && !MessageTime.hasClock(target) && referenceTimestampMillis != null) {
            val zone = java.time.ZoneId.systemDefault()
            val clock = java.time.Instant.ofEpochMilli(matchedExisting.deadlineMillis).atZone(zone).toLocalTime()
            parsedDeadline = MessageTime.date(target, referenceTimestampMillis)?.atTime(clock)?.atZone(zone)?.toInstant()?.toEpochMilli()
        }

        fun review(
            message: String,
            candidates: List<TaskEntity> = emptyList(),
            checkTime: Boolean = false,
            patch: TaskPatch = TaskPatch()
        ) =
            ParsedProposalItem(
                ProposalAction.NEEDS_REVIEW, targetTask = matchedExisting, patch = patch,
                candidates = candidates, timeUncertain = checkTime, changeSummary = message,
                evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )

        if ("取消" in clause && ChangeIntent.uncertainCancel(clause)) {
            return review("取消意图未确认，已保留原安排")
        }
        val wholeCancellation = cancellation?.wholeTask == true && subject.length >= 2 && subject !in GENERIC
        val requirementChange = cancellation?.detail
        if (cancellation != null && !wholeCancellation && requirementChange == null) {
            return review("请核对取消范围和原安排，确认后可在清单手动修改")
        }
        val inferredDate = referenceTimestampMillis == null && MessageTime.yearless(timeText) && parsedDeadline != null
        val dateWarning = if (inferredDate) MessageTime.reviewHint(parsedDeadline) else null
        if (matchedExisting == null && (isChangeIntent || cancellation != null || possible.isNotEmpty())) {
            val candidates = exact.ifEmpty { possible }
            return review(
                listOfNotNull(dateWarning, if (candidates.isEmpty()) "未匹配到原安排，请手动关联已有事项或忽略"
                    else "请选择对应事项，若均不匹配请忽略").joinToString("；"),
                candidates,
                checkTime = cancellation == null && (inferredDate || parsedDeadline == null && MessageTime.hinted(target)) && "时间不变" !in clause,
                patch = if (wholeCancellation) TaskPatch() else TaskPatch(deadlineMillis = parsedDeadline,
                    placeKeyword = parsedPlace, detailAppend = requirementChange ?: detail)
            ).copy(subject = subject, pendingAction = if (wholeCancellation) ProposalAction.CANCEL else ProposalAction.UPDATE)
        }

        if (dateWarning != null && cancellation == null) {
            return review(dateWarning, checkTime = true,
                patch = TaskPatch(title = title.takeIf { matchedExisting == null }, category = category.takeIf { matchedExisting == null },
                    deadlineMillis = parsedDeadline, placeKeyword = parsedPlace, detailAppend = detail))
        }
        if (MessageTime.hinted(MessageTime.target(timeText)) && parsedDeadline == null && cancellation == null && "时间不变" !in clause) {
            val patch = if (matchedExisting == null) {
                TaskPatch(title = title, category = category, placeKeyword = parsedPlace, detailAppend = listOfNotNull(detail, placeWarning).joinToString(" · ").ifBlank { null })
            } else {
                TaskPatch(
                    placeKeyword = parsedPlace?.takeUnless { it == matchedExisting.placeKeyword },
                    detailAppend = carryNote?.takeUnless { it in matchedExisting.detail }
                )
            }
            return review(listOfNotNull("无法确定通知中的具体时间，请对照原文选择日期和时间", placeWarning).joinToString("；"), checkTime = true, patch = patch)
        }

        if (matchedExisting != null) {
            // 增量 Patch：仅填写本句明确改动的字段，未提及字段保持 null
            val newPlace = parsedPlace?.takeIf { cancellation == null && it != matchedExisting.placeKeyword }
            val newDeadline = parsedDeadline?.takeIf { cancellation == null && it != matchedExisting.deadlineMillis }
            val newDetail = (requirementChange?.let(::listOf) ?: listOfNotNull(carryNote, rangeNote))
                .filterNot { it in matchedExisting.detail }.joinToString(" · ").ifBlank { null }
            val newCategory = TaskCategory.CLASS_VENUE.takeIf {
                category == it && matchedExisting.category == TaskCategory.STUDY &&
                    matchedExisting.sourceType != SourceType.MANUAL && matchedExisting in exact
            }

            if (wholeCancellation) {
                return ParsedProposalItem(
                    action = ProposalAction.CANCEL, targetTask = matchedExisting, patch = TaskPatch(),
                    changeSummary = "确认取消「${matchedExisting.title}」并撤销提醒",
                    evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            if (isChangeIntent && cancellation == null && parsedDeadline == null && newPlace == null && newDetail == null && newCategory == null) {
                return review("无法确定新的安排，请核对原文后手动修改")
            }
            if (newPlace == null && newDeadline == null && newDetail == null && newCategory == null) {
                if (placeWarning != null && cancellation == null) return review(placeWarning)
                return ParsedProposalItem(
                    action = ProposalAction.DUPLICATE,
                    targetTask = matchedExisting,
                    patch = TaskPatch(),
                    timeUncertain = messageTimestampMillis == null && MessageTime.hinted(clause),
                    changeSummary = if (messageTimestampMillis == null && MessageTime.hinted(clause)) {
                        "发送时间未知，请核对原文后手动调整事项时间"
                    } else "内容与当前已确认事项一致，无需重复创建",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }

            if (!isChangeIntent && (newDeadline != null || newPlace != null)) {
                return review("时间或地点与已确认事项冲突。请选择原事项后再次核对", listOf(matchedExisting),
                    patch = TaskPatch(deadlineMillis = newDeadline, placeKeyword = newPlace, detailAppend = newDetail))
                    .copy(targetTask = null, pendingAction = ProposalAction.UPDATE)
            }
            val summaryParts = mutableListOf<String>()
            if (newPlace != null) summaryParts.add("地点：${matchedExisting.placeKeyword ?: "未指定"} → $newPlace")
            if (newDeadline != null) summaryParts.add("时间已更新（确认后将自动撤销旧闹钟）")
            if (newDetail != null) summaryParts.add(if (requirementChange != null) newDetail else "新增要求：$newDetail")
            if (newCategory != null) summaryParts.add("类别：${newCategory.label}")
            if (placeWarning != null && cancellation == null) summaryParts.add(placeWarning)

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = matchedExisting,
                patch = TaskPatch(
                    deadlineMillis = newDeadline,
                    placeKeyword = newPlace,
                    detailAppend = newDetail,
                    category = newCategory
                ),
                timeUncertain = cancellation == null && parsedDeadline == null && MessageTime.hinted(target),
                changeSummary = summaryParts.joinToString("；"),
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        // 未命中旧事项 -> 创建新事项
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = title,
                detailAppend = listOfNotNull(detail, placeWarning).joinToString(" · ")
                    .ifBlank { if (isChangeIntent) "请核对最新变动细节" else "" },
                category = category,
                deadlineMillis = parsedDeadline,
                placeKeyword = parsedPlace
            ),
            timeUncertain = parsedDeadline == null,
            changeSummary = placeWarning,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private data class CampusCancellation(val subjectText: String, val wholeTask: Boolean, val detail: String? = null)

    private fun campusCancellation(clause: String): CampusCancellation? {
        if (!CANCELLATION_MENTION.containsMatchIn(clause)) return null
        val cancellation = CANCELLATION.find(clause) ?: return CampusCancellation(clause, false)
        if (clause.startsWith("取消集合环节")) return CampusCancellation("", false, clause)
        val before = clause.substring(0, cancellation.range.first).trim()
        val after = clause.substring(cancellation.range.last + 1).trim()
        val subject = before.ifEmpty { after }
        val detail = if (before.isNotEmpty() && cancellation.value == "取消") {
            when {
                SIGN_IN_REQUIREMENT.containsMatchIn(after) -> "最新要求：无需签到"
                else -> MATERIAL_REQUIREMENT.find(after)?.groupValues?.get(1)?.removeSuffix("要求")
                    ?.let { "最新要求：无需$it" }
            }
        } else null
        val wholeTask = !CANCEL_SCOPE.containsMatchIn(subject) && if (before.isEmpty()) {
            normalizedEventName(after) == normalizedEventName(MessageTime.eventSubject(after))
        } else PLAIN_CANCELLATION_END.matches(after.substringBefore("，").takeIf { "照常" in after } ?: after)
        return CampusCancellation(subject, wholeTask, detail)
    }

    private fun normalizedEventName(value: String): String = CampusNotice.name(value)

    private fun taskEventName(task: TaskEntity, knownPlaces: List<PlaceEntity>): String {
        // 旧版曾把地点追加到标题，换地点后旧后缀可能仍留在标题里。
        val suffix = TITLE_SUFFIX.find(task.title)
        val place = suffix?.groupValues?.get(1)
        val name = if (suffix != null && place != null &&
            (place == task.placeKeyword || extractRawPlace(place) == place || knownPlaces.any { it.name == place })
        ) task.title.substring(0, suffix.range.first) else task.title
        return normalizedEventName(name)
    }

    private fun extractTargetPlaceAfterChange(clause: String): String? {
        val target = PLACE_CHANGE.find(clause)?.groupValues?.get(1)?.trimStart() ?: return null
        if (MessageTime.hinted(target)) return null
        return PLACE_TOKEN.find(target)?.value?.trimEnd('上', '下', '中', '里', '的')
    }

    fun selectCandidate(item: ParsedProposalItem, task: TaskEntity, places: List<PlaceEntity>): ParsedProposalItem {
        require(!task.isCompleted && (task in item.candidates || item.pendingAction != null))
        item.pendingAction?.let { intended ->
            val patch = if (intended == ProposalAction.UPDATE && item.routeLayer == HybridTaskParseRouter.ROUTE_LAYER_L1 &&
                item.patch.deadlineMillis != null) {
                item.patch.copy(deadlineMillis = MessageTime.onOriginalDay(item.evidenceQuote, item.referenceTimestampMillis,
                    task.deadlineMillis) ?: item.patch.deadlineMillis)
            } else item.patch
            val unclear = item.timeUncertain && intended == ProposalAction.UPDATE
            val noFields = intended == ProposalAction.UPDATE && patch == TaskPatch()
            val linked = item.copy(targetTask = task, patch = patch, candidates = emptyList(), pendingAction = null,
                action = if (unclear || noFields) ProposalAction.NEEDS_REVIEW else intended,
                changeSummary = when {
                    intended == ProposalAction.CANCEL -> "确认取消「" + task.title + "」并撤销提醒"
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
                item.maskedPreview, task, item.referenceTimestampMillis)
        }
        return result.copy(
            sourceType = item.sourceType,
            notificationPackage = item.notificationPackage,
            notificationTitle = item.notificationTitle,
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
            placeKeyword = incoming.placeKeyword?.takeUnless { it == target.placeKeyword },
            detailAppend = incoming.detailAppend?.takeUnless { it.isBlank() || it in target.detail }
        )
        val updated = item.copy(action = if (patch == TaskPatch()) ProposalAction.DUPLICATE else ProposalAction.UPDATE,
            targetTask = target, patch = patch, changeSummary = "已找到同一事项，请核对变更")
        return TaskUpdateEngine.reviewProposal(updated, target)
    }

    private fun matchKnownPlace(clause: String, places: List<PlaceEntity>): String? {
        for (p in places) {
            if (clause.contains(p.name)) return p.name
            val aliases = p.aliases.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
            if (aliases.any { clause.contains(it) }) return p.name
        }
        return null
    }

    private fun extractRawPlace(clause: String): String? {
        return Regex("""(实验楼[A-Z0-9]*|\d+号楼丰巢柜|丰巢柜|东区菜鸟驿站|西区菜鸟驿站|菜鸟驿站|[一二三四五六]教\d*|图书馆|体育馆|南区操场|打印店)""")
            .find(clause)?.value
    }

    private fun extractCarryItem(clause: String): String? {
        val m = Regex("""(?:记得带|必带|携带|需带|请带|带上|准备|交一份|提交)\s*([A-Za-z0-9\u4e00-\u9fa5、和]{2,14})""").find(clause)
        return m?.groupValues?.getOrNull(1)?.let { "必带/要求：$it" }
    }

    companion object {
        private val DELIVERY_HINT = Regex("""取件码|菜鸟|丰巢|驿站|快递|包裹|滞留|换柜""")
        private val PARCEL_MOVE = Regex("""转放(?:至|到)?|改放(?:至|到)?|转至|转存(?:至|到)?|换柜(?:至|到)?|转柜(?:至|到)?""")
        private val PARCEL_CODE_CHANGE = Regex("""新取件码|新码|(?:取件码|柜机|柜号)(?:已)?(?:更新|更换|改为|换成)""")
        private val OLD_PARCEL_CODE = Regex("""(?:原|旧)取件码[^，,。；;\s]*(?:\s+[A-Za-z0-9-]+)?""")
        private val NUMBERED_LOCKER = Regex("""[\d一二三四五六七八九十]+号楼丰巢柜""")
        private val OVERDUE_WINDOW = Regex("""(?:超(?:过|出)?|满|滞留)\s*\d+\s*小时(?:后)?\s*(?:将)?收费""")
        private val BILL_HINT = Regex("""自动续费|连续包月|即将扣费|会员到期|账单提醒""")
        private val CAMPUS_EVENT_HINT = Regex("""毕业照|毕业合影|例会|取消|课|实验|教室|体测|面试|答辩|班会|年级大会|年级会议|培训会|培训讲座|讲座|宣讲会|作业|报告|图书馆|打印""")
        private val SUBJECT_CHANGE_FIELD = Regex("""(?:的?(?:上课时间|时间|地点|教室))$""")
        private val CHANGE_WORDS = Regex("""改到|调到|改为|换到|延期|宽限|顺延|取消|转放|改放|新增|补交""")
        private val PLACE_CHANGE = Regex("""(?:改到|调到|改为|改在|换到|换至|移至|改至|放至|放到)(.+)""")
        private val PLACE_TOKEN = Regex("""^[A-Za-z0-9\u4e00-\u9fa5]{2,12}""")
        private val TITLE_SUFFIX = Regex("""[（(]([^()（）]+)[）)]$""")
        private val PHOTO_CONTEXT = Regex("毕业照|拍照|合影")
        private val CANCELLATION_MENTION = Regex("""取消|停课""")
        private val CANCELLATION = Regex("""(?<!不)(?<!未)(?<!没有)(?:取消|停课)""")
        private val PLAIN_CANCELLATION_END = Regex("""(?:了|通知)?[。！!]*""")
        private val SIGN_IN_REQUIREMENT = Regex("""^签到(?:的?要求)?(?=$|[\s，,。！!])""")
        private val MATERIAL_REQUIREMENT = Regex("""^((?:携带|提交|上交)[\p{L}\p{N}、]{2,24})(?=$|[\s，,。！!])""")
        private val CANCEL_SCOPE = Regex("""签到|携带|提交|上交|延期|延后|推迟|顺延|要求""")
        private val GENERIC = setOf("作业", "报告", "实验", "面试", "课程", "答辩", "宣讲会")
        private val EVENTS = GENERIC + setOf("班会", "体测")
    }
}
