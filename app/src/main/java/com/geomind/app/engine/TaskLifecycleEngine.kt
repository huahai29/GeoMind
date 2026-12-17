package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity

/**
 * 闹钟广播携带的预期元数据（用于投递前与 Room 实时状态比对）
 */
data class ScheduledReminderPayload(
    val taskId: Long,
    val expectedVersion: Int,
    val expectedRemindAtMillis: Long,
    val expectedRequestCode: Int
) {
    val notificationTag: String get() = tag(taskId, expectedRequestCode)
    val actionIdentity: String get() = "$notificationTag/$expectedVersion/$expectedRemindAtMillis"

    companion object {
        fun tag(taskId: Long, requestCode: Int) = "reminder/$taskId/$requestCode"
    }
}

enum class ReminderDropReason {
    TASK_DELETED,
    TASK_COMPLETED,
    VERSION_MISMATCH,
    REMIND_TIME_MISMATCH,
    REQUEST_CODE_MISMATCH,
    ALREADY_RESOLVED,
    TOO_EARLY
}

sealed interface ReminderDeliveryDecision {
    /**
     * 校验通过：通知标题、详情、地点一律来自 Room 当前最新记录（而非广播 Intent 旧副本）
     */
    data class Deliver(
        val taskId: Long,
        val title: String,
        val detail: String,
        val placeKeyword: String?,
        val version: Int
    ) : ReminderDeliveryDecision

    data class Drop(val reason: ReminderDropReason) : ReminderDeliveryDecision
}

/**
 * 闹钟投递前二次校验器（纯本地可单测）
 * 防止改期、完成、删除后，已进入系统投递队列的旧闹钟误响。
 */
object ReminderDeliveryGuard {

    fun evaluate(
        payload: ScheduledReminderPayload,
        currentTask: TaskEntity?
    ): ReminderDeliveryDecision {
        if (currentTask == null || currentTask.id != payload.taskId) {
            return ReminderDeliveryDecision.Drop(ReminderDropReason.TASK_DELETED)
        }
        if (currentTask.isCompleted) {
            return ReminderDeliveryDecision.Drop(ReminderDropReason.TASK_COMPLETED)
        }
        if (currentTask.version != payload.expectedVersion) {
            return ReminderDeliveryDecision.Drop(ReminderDropReason.VERSION_MISMATCH)
        }
        if (currentTask.remindAtMillis != payload.expectedRemindAtMillis) {
            return ReminderDeliveryDecision.Drop(ReminderDropReason.REMIND_TIME_MISMATCH)
        }
        if (currentTask.alarmRequestCode != payload.expectedRequestCode) {
            return ReminderDeliveryDecision.Drop(ReminderDropReason.REQUEST_CODE_MISMATCH)
        }
        return ReminderDeliveryDecision.Deliver(
            taskId = currentTask.id,
            title = "防漏提醒：${currentTask.title}",
            detail = buildNotificationBody(currentTask),
            placeKeyword = currentTask.placeKeyword,
            version = currentTask.version
        )
    }

    /** 提交后仍允许用户在当前通知上操作，但同一广播不能再次提交。 */
    internal fun evaluateForDelivery(payload: ScheduledReminderPayload, task: TaskEntity?): ReminderDeliveryDecision {
        val current = evaluate(payload, task)
        return if (current is ReminderDeliveryDecision.Deliver && task?.reminderResolution != null)
            ReminderDeliveryDecision.Drop(ReminderDropReason.ALREADY_RESOLVED) else current
    }

    internal fun checkAtBroadcast(payload: ScheduledReminderPayload, task: TaskEntity?, received: Long): ReminderDeliveryDecision {
        val decision = evaluateForDelivery(payload, task)
        return if (decision is ReminderDeliveryDecision.Deliver && received < payload.expectedRemindAtMillis)
            ReminderDeliveryDecision.Drop(ReminderDropReason.TOO_EARLY) else decision
    }

    fun buildNotificationBody(task: TaskEntity): String {
        val parts = mutableListOf<String>()
        task.placeKeyword?.takeIf { it.isNotBlank() }?.let { parts.add("地点：$it") }
        task.detail.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        return parts.joinToString(" · ").ifBlank { "请及时确认安排" }
    }
}

/**
 * 闹钟底层调度抽象，便于在单元测试中验证重启恢复与精确闹钟权限关闭后的显式选择
 */
interface AlarmGateway {
    fun canScheduleExactAlarms(): Boolean
    fun scheduleExact(task: TaskEntity)
    fun scheduleInexact(task: TaskEntity)
    fun cancel(alarmRequestCode: Int, taskId: Long)
}

data class RescheduleReport(
    val exactPermissionGranted: Boolean,
    val scheduledExactTaskIds: List<Long>,
    val scheduledInexactTaskIds: List<Long>,
    val skippedTaskIds: List<Long>
)

internal enum class AlarmMode(val label: String) {
    EXACT("精确 setAlarmClock"),
    ORDINARY("普通提醒，可能延迟")
}

// 只对已存在且尚未提交的实例补偿，不能拿此窗口接受用户新建的过期提醒。
internal const val REMINDER_GRACE_MS = 15 * 60_000L
internal enum class ReminderWindow { INACTIVE, FUTURE, CATCH_UP, MISSED }

internal fun TaskEntity.reminderWindow(now: Long): ReminderWindow {
    val at = remindAtMillis
    return when {
        isCompleted || at == null || reminderResolution != null -> ReminderWindow.INACTIVE
        at > now -> ReminderWindow.FUTURE
        at >= now - REMINDER_GRACE_MS -> ReminderWindow.CATCH_UP
        else -> ReminderWindow.MISSED
    }
}

internal class ExactPermissionRequired : IllegalStateException("未调度，待授权精确闹钟")

/** 全屏权限不参与调度；拒绝精确且未明确选择普通提醒时，调用方不得确认待办队列。 */
internal fun scheduleCurrent(
    task: TaskEntity, now: Long, gateway: AlarmGateway, ordinaryAccepted: Boolean,
    recoverDue: Boolean = false
): AlarmMode? {
    when (task.reminderWindow(now)) {
        ReminderWindow.INACTIVE, ReminderWindow.MISSED -> return null
        ReminderWindow.CATCH_UP -> if (!recoverDue) return null
        ReminderWindow.FUTURE -> Unit
    }
    if (gateway.canScheduleExactAlarms()) {
        try {
            gateway.scheduleExact(task)
            return AlarmMode.EXACT
        } catch (error: SecurityException) {
            // 检查权限和申请闹钟之间可能撤权。其他平台错误仍按原错误记录、重试。
            if (gateway.canScheduleExactAlarms()) throw error
        }
    }
    if (!ordinaryAccepted) throw ExactPermissionRequired()
    gateway.scheduleInexact(task)
    return AlarmMode.ORDINARY
}

/**
 * 开机恢复（BOOT_COMPLETED / TIME_CHANGED / MY_PACKAGE_REPLACED）与
 * 精确闹钟权限恢复（ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED）共用重排协调器
 */
object AlarmRescheduleCoordinator {

    fun rescheduleAllActiveReminders(
        tasks: List<TaskEntity>,
        nowMillis: Long,
        gateway: AlarmGateway,
        ordinaryAccepted: Boolean = false
    ): RescheduleReport {
        val exactAllowed = gateway.canScheduleExactAlarms()
        val exactIds = mutableListOf<Long>()
        val inexactIds = mutableListOf<Long>()
        val skippedIds = mutableListOf<Long>()

        for (task in tasks) {
            val mode = try {
                scheduleCurrent(task, nowMillis, gateway, ordinaryAccepted)
            } catch (_: ExactPermissionRequired) {
                null
            }
            when (mode) {
                AlarmMode.EXACT -> exactIds.add(task.id)
                AlarmMode.ORDINARY -> inexactIds.add(task.id)
                null -> skippedIds.add(task.id)
            }
        }

        return RescheduleReport(
            exactPermissionGranted = exactAllowed,
            scheduledExactTaskIds = exactIds,
            scheduledInexactTaskIds = inexactIds,
            skippedTaskIds = skippedIds
        )
    }
}

data class TaskUpdateResult(
    val updatedTask: TaskEntity,
    val oldAlarmRequestCode: Int,
    val shouldCancelOldAlarm: Boolean,
    val shouldScheduleNewAlarm: Boolean,
    val placeBindingCleared: Boolean,
    val changeSummary: String
)

/**
 * 事项更新应用器（统一处理变更提议确认 & 手动编辑改期/改教室）：
 * 1. 只改教室/备注不改时间：保留原 remindAtMillis，但因 version 递增必须按新 version 重挂仍在未来的闹钟；
 * 2. 改期：撤销旧闹钟并按新时间重新注册；
 * 3. 成对地点绑定规则：
 *    - 仅改时间时保留原 placeId 绑定；
 *    - 改到未建档的新建筑时立即清除旧 placeId（置空），当次路线移除旧坐标并提示“新地点待选点”。
 */
object TaskUpdateEngine {

    fun toggleCompletion(old: TaskEntity, nowMillis: Long): TaskUpdateResult {
        val version = old.version + 1
        val updated = old.copy(
            isCompleted = !old.isCompleted,
            cancelledAtMillis = null,
            version = version,
            alarmRequestCode = nextAlarmRequestCode(old.alarmRequestCode, old.id, version, nowMillis),
            updatedAtMillis = nowMillis
        )
        return TaskUpdateResult(
            updatedTask = updated,
            oldAlarmRequestCode = old.alarmRequestCode,
            shouldCancelOldAlarm = true,
            shouldScheduleNewAlarm = !updated.isCompleted && (updated.remindAtMillis ?: 0L) > nowMillis,
            placeBindingCleared = false,
            changeSummary = if (updated.isCompleted) "标记已解决" else "恢复待办"
        )
    }

    internal fun snooze(old: TaskEntity, nowMillis: Long): TaskEntity {
        require(!old.isCompleted && old.remindAtMillis != null)
        val version = old.version + 1
        return old.copy(
            snoozedFromMillis = old.snoozedFromMillis ?: old.remindAtMillis,
            remindAtMillis = nowMillis + 5 * 60_000L,
            reminderResolution = null,
            alarmRequestCode = nextAlarmRequestCode(old.alarmRequestCode, old.id, version, nowMillis),
            version = version,
            updatedAtMillis = nowMillis
        )
    }

    fun previewReminder(old: TaskEntity, patch: TaskPatch, nowMillis: Long): Long? {
        val deadline = patch.change(PatchField.DEADLINE, patch.deadlineMillis).applyTo(old.deadlineMillis)
        val offset = patch.change(PatchField.REMINDER_OFFSET, patch.reminderOffsetMillis)
        if (offset == FieldChange.Clear || PatchField.DEADLINE in patch.clear) return null
        if (deadline == old.deadlineMillis && offset == FieldChange.Keep)
            return old.remindAtMillis?.takeIf { old.reminderResolution == null && it >= nowMillis - REMINDER_GRACE_MS }
        val previous = (old.snoozedFromMillis ?: old.remindAtMillis)?.let { old.deadlineMillis?.minus(it) }
        val lead = offset.applyTo(previous)
        if (lead != null && deadline != null) return (deadline - lead).takeIf { it > nowMillis }
        return if (old.remindAtMillis != null) computeDefaultRemindAt(deadline, nowMillis) else null
    }

    fun reviewProposal(proposal: ParsedProposalItem, latest: TaskEntity): ParsedProposalItem {
        val sentAt = proposal.sourceTimestampMillis
        if (sentAt != null && sentAt < latest.sourceTimestampMillis) {
            return proposal.copy(
                action = ProposalAction.STALE_SOURCE,
                targetTask = latest,
                patch = TaskPatch(),
                pendingAction = null, candidates = emptyList(), timeUncertain = false,
                changeSummary = "消息早于当前已确认的来源时间，已拦截更新"
            )
        }
        val original = when (proposal.action) {
            ProposalAction.CANCEL -> proposal.evidenceQuote.substringBefore("，")
            ProposalAction.UPDATE -> MessageTime.beforeChange(proposal.evidenceQuote)
            else -> null
        }
        if (!MessageTime.matchesOccurrence(original, proposal.referenceTimestampMillis, latest.deadlineMillis)) {
            return proposal.copy(action = ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), targetTask = null,
                pendingAction = null, candidates = emptyList(), timeUncertain = false,
                changeSummary = "原场次时间与所选事项不符，请核对清单，不会自动变更或取消")
        }
        return if (proposal.targetTask == latest) proposal else proposal.copy(
            targetTask = latest,
            changeSummary = "事项已更新，请按当前版本核对以下变更"
        )
    }

    fun applyProposalUpdate(
        old: TaskEntity,
        proposal: ParsedProposalItem,
        knownPlaces: List<PlaceEntity>,
        nowMillis: Long,
        overrideRemindAtMillis: Long? = null,
        useOverrideRemindAt: Boolean = false,
        selectedPlace: PlaceEntity? = null
    ): TaskUpdateResult {
        require(proposal.action == ProposalAction.UPDATE || proposal.action == ProposalAction.CANCEL)
        require(!old.isCompleted && proposal.targetTask?.id == old.id && proposal.targetTask.version == old.version) {
            "目标事项已变化，需重新核对"
        }
        // 确认取消仅改变完成状态与提醒；不采信附带的位置或备注等字段。
        val cancelled = proposal.action == ProposalAction.CANCEL
        val patch = if (cancelled) TaskPatch() else proposal.patch
        val newDeadline = patch.change(PatchField.DEADLINE, patch.deadlineMillis).applyTo(old.deadlineMillis)

        // 闹钟默认可选：
        // - 若用户在确认弹窗中显式设置了/关闭了闹钟（useOverrideRemindAt == true），以用户选择为准；
        // - 否则仅在原事项原本已开启闹钟时保留或跟随新截止时间重算，未开闹钟的事项绝不擅自打开。
        val newRemindAt = when {
            cancelled -> null
            useOverrideRemindAt -> overrideRemindAtMillis?.takeIf { it > nowMillis }
            newDeadline == old.deadlineMillis && patch.reminderOffsetMillis == null &&
                PatchField.REMINDER_OFFSET !in patch.clear && PatchField.DEADLINE !in patch.clear -> old.remindAtMillis
            else -> previewReminder(old, patch, nowMillis)
        }

        val incoming = patch.change(PatchField.PLACE, patch.placeKeyword)
        val chosen = selectedPlace.takeUnless { cancelled }
        val binding = patch.change(PatchField.PLACE_ID, chosen?.id ?: patch.placeId)
        val (resolvedId, newPlaceKeyword, _) = when {
            incoming == FieldChange.Clear -> Triple(null, null, old.placeId != null)
            chosen != null -> Triple(chosen.id, chosen.name, false)
            else -> resolveUpdatedPlace(old.placeId, old.placeKeyword, incoming.applyTo(null), knownPlaces)
        }
        val newPlaceId = if (incoming == FieldChange.Clear) null else binding.applyTo(resolvedId)
        val bindingCleared = old.placeId != null && newPlaceId == null
        val notes = if (patch.detailReplace != null || patch.detailAppend != null)
            mergeDetail(old.detail, patch.detailReplace, patch.detailAppend) else null
        val mergedDetail = patch.change(PatchField.DETAIL, notes).applyTo(old.detail).orEmpty()

        val newVersion = old.version + 1
        val newReqCode = nextAlarmRequestCode(old.alarmRequestCode, old.id, newVersion, nowMillis)

        // 若新消息没有可信时间戳，保留已有可信 sourceTimestampMillis 防止后续旧消息绕过保护
        val effectiveSourceTimestamp = proposal.sourceTimestampMillis?.let { incomingTs ->
            maxOf(old.sourceTimestampMillis, incomingTs)
        } ?: old.sourceTimestampMillis

        val updated = old.copy(
            isCompleted = cancelled || old.isCompleted,
            cancelledAtMillis = nowMillis.takeIf { cancelled },
            title = patch.change(PatchField.TITLE, patch.title).applyTo(old.title) ?: "未命名事项",
            category = patch.category ?: old.category,
            detail = mergedDetail,
            deadlineMillis = newDeadline,
            remindAtMillis = newRemindAt,
            snoozedFromMillis = old.snoozedFromMillis.takeIf {
                !cancelled && !useOverrideRemindAt && newDeadline == old.deadlineMillis && newRemindAt == old.remindAtMillis
            },
            reminderResolution = old.reminderResolution.takeIf {
                !cancelled && newDeadline == old.deadlineMillis && newRemindAt == old.remindAtMillis
            },
            alarmRequestCode = newReqCode,
            placeId = newPlaceId,
            placeKeyword = newPlaceKeyword,
            sourceType = proposal.sourceType,
            sourceApp = proposal.sourceApp,
            sourceQuote = proposal.evidenceQuote,
            sourceTimestampMillis = effectiveSourceTimestamp,
            version = newVersion,
            updatedAtMillis = nowMillis
        )

        val shouldScheduleNew = updated.reminderWindow(nowMillis) in
            setOf(ReminderWindow.FUTURE, ReminderWindow.CATCH_UP)

        return TaskUpdateResult(
            updatedTask = updated,
            oldAlarmRequestCode = old.alarmRequestCode,
            shouldCancelOldAlarm = true,
            shouldScheduleNewAlarm = shouldScheduleNew,
            placeBindingCleared = bindingCleared,
            changeSummary = proposal.changeSummary ?: buildManualChangeSummary(old, updated)
        )
    }

    /**
     * 手动编辑事项（用于 Phase 1 真机锁屏验收：改期、只改教室、改到未建档楼）
     */
    fun applyManualEdit(
        old: TaskEntity,
        newTitle: String = old.title,
        newDetail: String = old.detail,
        newPlaceKeyword: String? = old.placeKeyword,
        explicitPlaceId: Long? = null,
        newDeadlineMillis: Long? = old.deadlineMillis,
        newRemindAtMillis: Long? = old.remindAtMillis,
        knownPlaces: List<PlaceEntity>,
        nowMillis: Long
    ): TaskUpdateResult {
        val (resolvedPlaceId, resolvedPlaceKeyword, bindingCleared) = if (explicitPlaceId != null) {
            val matched = knownPlaces.firstOrNull { it.id == explicitPlaceId }
            Triple(matched?.id, matched?.name ?: newPlaceKeyword, false)
        } else if (newPlaceKeyword.isNullOrBlank()) {
            Triple(null, null, old.placeId != null)
        } else {
            resolveUpdatedPlace(
                oldPlaceId = old.placeId,
                oldPlaceKeyword = old.placeKeyword,
                incomingPlaceKeyword = newPlaceKeyword,
                knownPlaces = knownPlaces
            )
        }

        val newVersion = old.version + 1
        val newReqCode = nextAlarmRequestCode(old.alarmRequestCode, old.id, newVersion, nowMillis)

        val updated = old.copy(
            title = newTitle.trim().ifBlank { old.title },
            detail = newDetail.trim(),
            deadlineMillis = newDeadlineMillis,
            remindAtMillis = newRemindAtMillis,
            snoozedFromMillis = old.snoozedFromMillis.takeIf {
                newDeadlineMillis == old.deadlineMillis && newRemindAtMillis == old.remindAtMillis
            },
            reminderResolution = old.reminderResolution.takeIf {
                newDeadlineMillis == old.deadlineMillis && newRemindAtMillis == old.remindAtMillis
            },
            alarmRequestCode = newReqCode,
            placeId = resolvedPlaceId,
            placeKeyword = resolvedPlaceKeyword,
            version = newVersion,
            updatedAtMillis = nowMillis
        )

        val shouldScheduleNew = updated.reminderWindow(nowMillis) in
            setOf(ReminderWindow.FUTURE, ReminderWindow.CATCH_UP)

        return TaskUpdateResult(
            updatedTask = updated,
            oldAlarmRequestCode = old.alarmRequestCode,
            shouldCancelOldAlarm = true,
            shouldScheduleNewAlarm = shouldScheduleNew,
            placeBindingCleared = bindingCleared,
            changeSummary = buildManualChangeSummary(old, updated)
        )
    }

    fun matchKnownPlace(keyword: String?, knownPlaces: List<PlaceEntity>): PlaceEntity? =
        placeCandidates(keyword, knownPlaces).singleOrNull()

    fun placeCandidates(keyword: String?, knownPlaces: List<PlaceEntity>): List<PlaceEntity> {
        val kw = keyword?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val exact = knownPlaces.filter { ClassroomNumber.same(it.name, kw) }
        if (exact.isNotEmpty()) return exact
        return knownPlaces.filter { place ->
            place.aliases.split(",", "，").any { alias -> ClassroomNumber.same(alias, kw) }
        }
    }

    /**
     * 成对地点绑定规则：
     * - 地点关键词未变（如仅改时间）-> 严格保留原 placeId；
     * - 地点关键词变更 -> 尝试匹配已知地点；若未建档则清除旧 placeId（置空）。
     */
    private fun resolveUpdatedPlace(
        oldPlaceId: Long?,
        oldPlaceKeyword: String?,
        incomingPlaceKeyword: String?,
        knownPlaces: List<PlaceEntity>
    ): Triple<Long?, String?, Boolean> {
        val normalizedIncoming = incomingPlaceKeyword?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedIncoming == null || ClassroomNumber.same(normalizedIncoming, oldPlaceKeyword)) {
            return Triple(oldPlaceId, oldPlaceKeyword, false)
        }
        val matched = matchKnownPlace(normalizedIncoming, knownPlaces)
        return if (matched != null) {
            Triple(matched.id, matched.name, false)
        } else {
            Triple(null, normalizedIncoming, oldPlaceId != null)
        }
    }

    /**
     * detail_replace 优先定位并替换旧取件码，保留同一条详情里的柜号/货架等其余信息
     */
    fun mergeDetail(
        oldDetail: String,
        detailReplace: String?,
        detailAppend: String?
    ): String {
        var result = oldDetail
        if (!detailReplace.isNullOrBlank()) {
            val newCodeMatch = PickupCodes.prefixed.find(detailReplace)?.groups?.get(2)
            val oldCodeMatch = PickupCodes.prefixed.find(result)?.groups?.get(2)
            result = when {
                newCodeMatch != null && oldCodeMatch != null -> result.replaceRange(oldCodeMatch.range, newCodeMatch.value)
                newCodeMatch != null && result.isNotBlank() -> "$result | $detailReplace"
                else -> detailReplace
            }
        }
        if (!detailAppend.isNullOrBlank() && !result.contains(detailAppend)) {
            result = if (result.isBlank()) detailAppend else "$result | $detailAppend"
        }
        return result
    }

    fun computeDefaultRemindAt(deadlineMillis: Long?, nowMillis: Long): Long? {
        if (deadlineMillis == null || deadlineMillis <= nowMillis) return null
        val twoHoursBefore = deadlineMillis - 2L * 3600_000L
        return if (twoHoursBefore > nowMillis) {
            twoHoursBefore
        } else {
            // 若距截止不足 2 小时但超过 1 分钟，安排在截止前 1 分钟或当前+1分钟（不晚于截止）
            minOf(deadlineMillis, nowMillis + 60_000L)
        }
    }

    fun nextAlarmRequestCode(
        oldRequestCode: Int,
        taskId: Long,
        newVersion: Int,
        nowMillis: Long
    ): Int {
        var candidate = (((nowMillis xor (taskId * 31L) xor (newVersion * 997L)) and 0x7FFFFFFF).toInt())
        if (candidate == 0 || candidate == oldRequestCode) {
            candidate = ((oldRequestCode + 1) and 0x7FFFFFFF).coerceAtLeast(1)
        }
        return candidate
    }

    private fun buildManualChangeSummary(old: TaskEntity, updated: TaskEntity): String {
        val parts = mutableListOf<String>()
        if (old.placeKeyword != updated.placeKeyword) {
            parts.add("地点：${old.placeKeyword ?: "未指定"} → ${updated.placeKeyword ?: "未指定"}")
        }
        if (old.remindAtMillis != updated.remindAtMillis || old.deadlineMillis != updated.deadlineMillis) {
            parts.add("时间已更新（旧闹钟已撤销）")
        }
        if (old.detail != updated.detail) {
            parts.add("备注已更新")
        }
        return parts.joinToString("；").ifBlank { "信息已更新（v${updated.version}）" }
    }
}
