package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory

internal fun parseRequestedAction(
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

internal fun matchKnownPlace(clause: String, places: List<PlaceEntity>): String? {
    for (p in places) {
        if (clause.contains(p.name)) return p.name
        val aliases = p.aliases.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
        if (aliases.any { clause.contains(it) }) return p.name
    }
    return null
}

internal fun extractRawPlace(clause: String): String? {
    return Regex("""(实验楼[A-Z0-9]*|\d+号楼丰巢柜|丰巢柜|东区菜鸟驿站|西区菜鸟驿站|菜鸟驿站|[一二三四五六]教\d*|图书馆|体育馆|南区操场|打印店)""")
        .find(clause)?.value
}

internal fun extractCarryItem(clause: String, includeSubmission: Boolean = true): String? {
    val submission = if (includeSubmission) "|提交" else ""
    val m = Regex("""(?:记得带|必带|携带|需带|请带|带上|准备|交一份$submission)\s*([A-Za-z0-9\u4e00-\u9fa5、和]{2,24})""").find(clause)
    return m?.groupValues?.getOrNull(1)?.let { "必带/要求：$it" }
}
