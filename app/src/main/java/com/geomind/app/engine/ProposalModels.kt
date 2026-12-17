package com.geomind.app.engine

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

internal val ParsedProposalItem.completionConflict: Boolean
    get() {
        val target = targetTask ?: return false
        return (routeLayer == ConversationCompletion.LAYER || routeLayer == IMPORT_COMPLETION) && (
            patch.placeKeyword != null && (target.placeId != null || !target.placeKeyword.isNullOrBlank()) ||
                patch.deadlineMillis != null && target.deadlineMillis != null
            )
    }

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
    require(canChooseDeadline || action == ProposalAction.CREATE)
    return copy(
        action = if (targetTask == null) ProposalAction.CREATE else ProposalAction.UPDATE,
        patch = patch.copy(deadlineMillis = deadline, clear = patch.clear - PatchField.DEADLINE),
        candidates = emptyList(),
        timeUncertain = false,
        changeSummary = "已核对日期和时间"
    )
}

/** 保留地点时一并保留坐标，保留时间时一并保留关联的提醒提前量。 */
internal fun ParsedProposalItem.keepingOriginal(fields: Set<PatchField>): ParsedProposalItem {
    if (action != ProposalAction.UPDATE || fields.isEmpty()) return this
    var selected = patch
    if (PatchField.PLACE in fields) {
        selected = selected.copy(
            placeKeyword = null, placeId = null,
            clear = selected.clear - PatchField.PLACE - PatchField.PLACE_ID
        )
    }
    if (PatchField.DEADLINE in fields) {
        selected = selected.copy(
            deadlineMillis = null, reminderOffsetMillis = null,
            clear = selected.clear - PatchField.DEADLINE - PatchField.REMINDER_OFFSET
        )
    }
    // 让写入引擎按实际采纳的字段生成历史摘要。
    return copy(patch = selected, changeSummary = null)
}
