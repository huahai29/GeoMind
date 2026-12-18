package com.geomind.app.engine

import com.geomind.app.data.entity.TaskEntity

internal const val IMPORT_COMPLETION = "IMPORT_COMPLETION"

internal fun importCompletion(
    raw: String, source: String, sent: Long?, reference: Long?, tasks: List<TaskEntity>
): ParsedProposalItem? {
    val patch = CompletionFragment.parse(raw, reference) ?: return null
    val candidates = tasks.filter {
        val missing = it.missingScheduleFields()
        missing.isNotEmpty() &&
            (patch.placeKeyword == null || PatchField.PLACE in missing) &&
            (patch.deadlineMillis == null || PatchField.DEADLINE in missing)
    }
    return ParsedProposalItem(
        ProposalAction.NEEDS_REVIEW, patch = patch, candidates = candidates,
        sourceApp = source, sourceTimestampMillis = sent, referenceTimestampMillis = reference,
        evidenceQuote = raw, routeLayer = IMPORT_COMPLETION, pendingAction = ProposalAction.UPDATE,
        changeSummary = "请选择要补全的事项，确认后才会保存"
    )
}

/** 候选可能在排队时删除、完成或撤销。展示和点击时都按当前清单重新核对。 */
internal fun ParsedProposalItem.liveChoices(tasks: List<TaskEntity>): ParsedProposalItem {
    val active = tasks.filter { !it.isCompleted && it.cancelledAtMillis == null }.associateBy { it.id }
    return copy(candidates = candidates.mapNotNull { active[it.id] })
}

private val withdrawn = Regex("取消|停课|作废|撤销|不再举行|不举行|不用来|不举办|暂停举行")

internal val ParsedProposalItem.isUnresolvedNew: Boolean
    get() = action == ProposalAction.NEEDS_REVIEW && targetTask == null && candidates.isEmpty() &&
        pendingAction == null && routeLayer == HybridTaskParseRouter.ROUTE_LAYER_L1 &&
        patch.title == "校园通知" && !ChangeIntent.matches(evidenceQuote) &&
        !withdrawn.containsMatchIn(evidenceQuote) && !ClauseScope.background(evidenceQuote)

internal val ParsedProposalItem.canStartNew: Boolean
    get() = isUnresolvedNew || action == ProposalAction.NEEDS_REVIEW && pendingAction == ProposalAction.UPDATE &&
        targetTask == null && (candidates.isEmpty() || routeLayer == IMPORT_COMPLETION) &&
        !withdrawn.containsMatchIn(evidenceQuote)

internal fun ParsedProposalItem.startNew(title: String): ParsedProposalItem {
    require(canStartNew && title.isNotBlank())
    val name = title.trim()
    return copy(action = ProposalAction.CREATE, pendingAction = null, candidates = emptyList(),
        patch = patch.copy(title = name, category = patch.category ?: CampusNotice.category(name)),
        changeSummary = null)
}

internal fun ParsedProposalItem.suggestedTitle(): String? {
    val prefix = MessageTime.beforeChange(evidenceQuote) ?: evidenceQuote
    return patch.title?.takeUnless { it == "校园通知" } ?: CampusNotice.inferTitle(prefix, MessageTime.eventSubject(prefix))
        .takeUnless { it == "校园通知" } ?: subject?.takeIf { it.isNotBlank() }
}

// 对照的是原场次，只有变更后的时间才应进入增量修改。
internal fun ParsedProposalItem.isPlaceOnlyChange(): Boolean {
    if (patch.placeKeyword.isNullOrBlank() || patch.deadlineMillis != null ||
        PatchField.DEADLINE in patch.clear) return false
    val target = MessageTime.target(evidenceQuote)
    return !MessageTime.hinted(target) && !Regex("推迟|顺延|改期|延期|提前|延后|时间待定").containsMatchIn(evidenceQuote)
}

internal fun ParsedProposalItem.matchesSelectedOccurrence(original: String?, deadline: Long?): Boolean {
    if (MessageTime.matchesOccurrence(original, referenceTimestampMillis, deadline)) return true
    // 无发送日期的“明天”无法定位到某一天。仅手动选定的换地点允许核对原时刻，明确的日期或时刻不符仍拦截。
    if (action != ProposalAction.UPDATE || referenceTimestampMillis != null || deadline == null ||
        original == null || !isPlaceOnlyChange() || !timeUncertain) return false
    val clock = original.replace(Regex("大后天|后天|明天|今天|昨天"), "")
    return clock != original && !MessageTime.hasDateHint(clock) && MessageTime.matchesOccurrence(clock, null, deadline)
}

private val carryPrefix = Regex("""^(?:必带/要求|必带|要求|请携带|携带|记得带|需带|请带|带上)[：:\s]*""")
internal fun mergedRequirements(vararg notes: String?): String? =
    notes.filterNotNull().flatMap { it.split('·') }.map(String::trim).filter(String::isNotEmpty)
        .distinctBy { it.replace(carryPrefix, "").replace(Regex("""\s+"""), "") }
        .joinToString(" · ").ifEmpty { null }
