package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

internal fun parseCampusEventClause(
    clause: String,
    sourceApp: String,
    messageTimestampMillis: Long?,
    activeTasks: List<TaskEntity>,
    knownPlaces: List<PlaceEntity>,
    maskedPreview: String,
    selected: TaskEntity? = null,
    referenceTimestampMillis: Long? = messageTimestampMillis,
    nowMillis: Long = System.currentTimeMillis(),
    dateContext: String? = null
): ParsedProposalItem {
    val isChangeIntent = CHANGE_WORDS.containsMatchIn(clause) || ChangeIntent.matches(clause)
    val assignment = CampusAssignment.from(clause).takeUnless { isChangeIntent }
    val agendaTitle = CampusAgenda.title(clause).takeUnless { isChangeIntent }
    val target = MessageTime.target(clause)
    val venueTarget = if (isChangeIntent && "地点改为" in clause) clause.substringAfterLast("地点改为") else target
    val place = when {
        assignment?.platform != null || "发到班级群" in clause -> CampusNotice.Place()
        assignment?.physicalPlace != null -> CampusNotice.place("地点：" + assignment.physicalPlace, knownPlaces)
        agendaTitle != null || assignment != null -> CampusNotice.place(CampusAgenda.primary(target), knownPlaces)
        else -> CampusNotice.place(venueTarget, knownPlaces)
    }
    val parsedPlace = if ("地点不变" in clause || "地点照常" in clause) null
        else place.name ?: if (place.uncertain) null else extractTargetPlaceAfterChange(clause)
    val rawTime = CampusNotice.timeText(if (agendaTitle != null || assignment != null) CampusAgenda.primary(clause) else clause)
    val ownTime = if (isChangeIntent) rawTime.substringBefore("，地点改为").substringBefore(",地点改为") else rawTime
    val timeText = if (dateContext == null || MessageTime.hasDateHint(ownTime)) ownTime else "$dateContext $ownTime"
    // 新识别的口语安排不能把未说明上午/下午的“两点”写成凌晨两点。
    val ambiguousClock = (agendaTitle != null || assignment != null) && MessageTime.ambiguousClock(timeText) && !MessageTime.hasExplicitRange(timeText)
    val schedule = if (ambiguousClock) null else MessageTime.schedule(timeText, referenceTimestampMillis)
    var parsedDeadline = schedule?.start.takeUnless { "时间不变" in clause }
    val carryNote = extractCarryItem(clause, includeSubmission = assignment == null) ?: clause.substringAfter("补充", "")
        .trim('：', ':', '，', ' ').takeIf { it.isNotBlank() }
    val rangeNote = schedule?.rangeText?.let { "活动时间：$it" }
    val supplemental = CampusAgenda.details(clause, parsedDeadline).takeUnless { isChangeIntent }.orEmpty()
    val detail = (listOfNotNull(carryNote, rangeNote) + assignment?.details.orEmpty() + supplemental).joinToString(" · ").ifBlank { null }
    val placeWarning = if (place.uncertain) "地点不明确，请核对原文" else null
    val cancellation = campusCancellation(clause).takeUnless { ChangeIntent.reschedule(clause) && "取消延期" !in clause }
    val subjectText = (cancellation?.subjectText ?: MessageTime.beforeChange(clause) ?: clause)
        .substringBefore("仍在").substringBefore("将在").substringBefore("在上课").substringBefore("原定在")
    val rawSubject = MessageTime.eventSubject(subjectText).replace(SUBJECT_CHANGE_FIELD, "")
    val subject = ChangeIntent.topic(rawSubject.substringBefore("补充"))
    val title = assignment?.title ?: agendaTitle ?: Regex("""(?:开|参加|召开)([\p{L}\d]{2,18}例会)""").find(clause)?.groupValues?.get(1)
        ?: if (subject.length >= 2 && MessageTime.beforeChange(clause) != null) rawSubject
        else CampusNotice.inferTitle(clause, rawSubject).let { inferred ->
            if (isChangeIntent || inferred != "校园通知") inferred
            else CampusActionTitle.concise(maskedPreview, parsedPlace) ?: inferred
        }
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
    val dateWarning = if (inferredDate) MessageTime.reviewHint(parsedDeadline, isChangeIntent, nowMillis) else null
    if (matchedExisting == null && (isChangeIntent || cancellation != null || possible.isNotEmpty())) {
        val candidates = exact.ifEmpty { possible }
        return review(
            listOfNotNull(dateWarning, if (candidates.isEmpty()) "未匹配到原安排，请手动关联已有事项或忽略"
                else "请选择对应事项，若均不匹配请忽略").joinToString("；"),
            candidates,
            checkTime = cancellation == null && (inferredDate || parsedDeadline == null && (MessageTime.hinted(target) ||
                referenceTimestampMillis == null && occurrence?.let(MessageTime::hinted) == true)) && "时间不变" !in clause,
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
                placeKeyword = parsedPlace?.takeUnless { ClassroomNumber.same(it, matchedExisting.placeKeyword) },
                detailAppend = carryNote?.takeUnless { it in matchedExisting.detail }
            )
        }
        return review(listOfNotNull(MessageTime.incompleteReview(timeText, referenceTimestampMillis, isChangeIntent), placeWarning).joinToString("；"), checkTime = true, patch = patch)
    }

    if (matchedExisting != null) {
        // 增量 Patch：仅填写本句明确改动的字段，未提及字段保持 null
        val newPlace = parsedPlace?.takeIf { cancellation == null && !ClassroomNumber.same(it, matchedExisting.placeKeyword) }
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
    } else after.trimStart('，', ',', ' ') in setOf("大家不用去了", "不用去了", "具体恢复时间另行通知") || PLAIN_CANCELLATION_END.matches(after.substringBefore("，").takeIf { "照常" in after } ?: after)
    return CampusCancellation(subject, wholeTask, detail)
}

internal fun normalizedEventName(value: String): String = CampusNotice.name(value)

internal fun taskEventName(task: TaskEntity, knownPlaces: List<PlaceEntity>): String {
    // 旧版曾把地点追加到标题，换地点后旧后缀可能仍留在标题里。
    val suffix = TITLE_SUFFIX.find(task.title)
    val place = suffix?.groupValues?.get(1)
    val name = if (suffix != null && place != null &&
        (ClassroomNumber.same(place, task.placeKeyword) || extractRawPlace(place) == place || knownPlaces.any { it.name == place })
    ) task.title.substring(0, suffix.range.first) else task.title
    return normalizedEventName(name)
}

internal fun extractTargetPlaceAfterChange(clause: String): String? {
    val target = PLACE_CHANGE.find(clause)?.groupValues?.get(1)?.trimStart() ?: return null
    if (MessageTime.hinted(target)) return null
    return PLACE_TOKEN.find(target)?.value?.trimEnd('上', '下', '中', '里', '的')
}

internal fun parseParallelInstruction(
    segment: CampusNotice.ScopedClause, masked: String, source: String, sent: Long?, reference: Long?
): ParsedProposalItem? {
    val title = CampusActionTitle.instructionTitle(masked) ?: return null
    return ParsedProposalItem(
        ProposalAction.CREATE,
        patch = TaskPatch(title = title, category = TaskCategory.LIFE,
            detailAppend = IntentSummary.partial(segment.text, reference) ?: masked),
        timeUncertain = MessageTime.hinted(segment.text), evidenceQuote = segment.evidence,
        maskedPreview = masked, sourceApp = source, sourceTimestampMillis = sent
    )
}
