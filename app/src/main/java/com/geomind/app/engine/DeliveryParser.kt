package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

internal fun parseDeliveryClause(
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
    val placeMatch = DeliveryNoticeFields.destination(targetText, moved = targetText != clause)
        ?: NUMBERED_LOCKER.find(targetText)?.value ?: matchKnownPlace(targetText, knownPlaces)
        ?: extractRawPlace(targetText) ?: NUMBERED_LOCKER.find(clause)?.value
        ?: matchKnownPlace(clause, knownPlaces) ?: extractRawPlace(clause)
    val isOverdueWarning = clause.contains("收费") || clause.contains("滞留") || clause.contains("超时")
    val isCabinetMoved = PARCEL_MOVE.containsMatchIn(clause) || PARCEL_CODE_CHANGE.containsMatchIn(clause)
    val warning = if (isOverdueWarning) OVERDUE_WINDOW.find(clause)?.value ?: "滞留/超时收费预警" else null
    val cutoff = DeliveryNoticeFields.pickupCutoff(clause, referenceTimestampMillis)
    val detail = listOfNotNull(code?.let { "取件码：$it" }, warning,
        DeliveryNoticeFields.carrier(clause)?.let { "承运商：$it" }, DeliveryNoticeFields.openingHours(clause))
    val creation = TaskPatch(
        title = "${placeMatch.orEmpty()}取快递", category = TaskCategory.DELIVERY,
        detailAppend = detail.joinToString(" · ").ifBlank { "收到新快递通知" },
        deadlineMillis = cutoff.millis, placeKeyword = placeMatch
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
        timeUncertain = cutoff.uncertain,
        evidenceQuote = clause,
        sourceApp = sourceApp,
        sourceTimestampMillis = messageTimestampMillis,
        maskedPreview = maskedPreview
    )
}
