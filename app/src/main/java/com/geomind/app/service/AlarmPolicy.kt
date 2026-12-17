package com.geomind.app.service

import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDropReason
import com.geomind.app.engine.AlarmMode
import com.geomind.app.engine.ScheduledReminderPayload

internal data class AlarmCapabilities(
    val exact: Boolean, val fullScreen: Boolean, val notifications: Boolean,
    val channel: Boolean, val sound: Boolean
) {
    val canPost get() = notifications && channel
    val useFullScreen get() = canPost && fullScreen
    val status get() = "通知" + enabled(notifications) + " · 渠道" + enabled(channel) +
        " · 铃声" + enabled(sound) + " · 全屏" + enabled(fullScreen)
    private fun enabled(value: Boolean) = if (value) "开" else "关"
}

internal fun ReminderDeliveryDecision.guardResult(task: TaskEntity?): String =
    when (this) {
        is ReminderDeliveryDecision.Deliver -> "有效"
        is ReminderDeliveryDecision.Drop -> when {
            reason == ReminderDropReason.TASK_DELETED -> "已删除"
            task?.remindAtMillis == null -> "已取消"
            reason == ReminderDropReason.TASK_COMPLETED -> "已完成"
            reason == ReminderDropReason.VERSION_MISMATCH -> "旧版本拦截"
            reason == ReminderDropReason.REMIND_TIME_MISMATCH -> "提醒时间不符"
            reason == ReminderDropReason.ALREADY_RESOLVED -> "实例已处理"
            reason == ReminderDropReason.TOO_EARLY -> "未到新提醒时间"
            else -> "请求码不符"
        }
    }

/** 同一个实例内判断，等待授权、调度失败、撤销均不等于系统漏发广播。 */
internal fun List<ReminderTrace>.broadcastCheckAt(): Long? {
    val scheduled = filter { it.stage == "调度" }.maxByOrNull { it.id } ?: return null
    if (scheduled.result.startsWith("未调度") || scheduled.result.contains("失败") ||
        any { it.stage == "广播" || it.stage == "操作" && it.result == "撤销" && it.id >= scheduled.id }) return null
    // 允许普通提醒延迟；到期只提示尚无广播，不等同于断言漏响。
    return scheduled.planned + if (scheduled.result == AlarmMode.ORDINARY.label) 60 * 60_000L else 0L
}

internal fun List<ReminderTrace>.missingBroadcast(now: Long): Boolean =
    broadcastCheckAt()?.let { it < now } == true

internal fun TaskEntity.alarmPayload() =
    ScheduledReminderPayload(id, version, requireNotNull(remindAtMillis), alarmRequestCode)
