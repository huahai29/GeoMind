package com.geomind.app.ui

import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.NotificationWhitelistConfig

internal enum class ClearTarget(val label: String) {
    AUDIT("解析审计"), PRIVACY("隐私诊断"), REMINDERS("提醒诊断"), ALL("本机全部数据");

    val warning: String get() = when (this) {
        ALL -> "将清除本机全部事项、地点、导入记录、白名单、云解析配置、历史和诊断记录，并撤销全部未触发的闹钟。此操作不可恢复。"
        else -> "仅删除${label}记录，保留待办和已设置的闹钟。此操作不可恢复。"
    }
}

internal fun NotificationWhitelistConfig.restoreRemoval(
    appId: String, entry: FollowedConversation, removedAt: Long, generation: Long
): NotificationWhitelistConfig {
    // 不允许清空设置或后续撤权后，旧撤销条重新授权。
    if (generation != removedAt || allApps().none { it.id == appId }) return this
    return withAppConversations(appId, conversationsForApp(appId) + entry)
}

internal val reminderSteps = listOf("创建", "调度", "广播", "校验", "通知", "操作")

internal fun ReminderTrace.isProblem() =
    result.contains("失败") || result.startsWith("未调度") || result.startsWith("无法") ||
        (stage == "校验" && result != "有效")

internal fun ReminderTrace.displayTitle(hidden: Boolean, tasks: List<TaskEntity>): String {
    if (hidden) return "事项提醒"
    // 改期后旧实例不能借用新版本的标题，更不能在隐藏详情时回显。
    return tasks.firstOrNull { it.id == taskId && it.version == version }?.title ?: "事项提醒"
}

internal fun suggestPlaceName(current: String, edited: Boolean, poi: String?): String =
    if (edited && current.isNotBlank()) current else poi?.trim()?.takeIf(String::isNotEmpty) ?: current

internal fun permissionsReady(grants: List<Boolean>, connected: Boolean) =
    grants.size == 4 && grants.all { it } && connected
