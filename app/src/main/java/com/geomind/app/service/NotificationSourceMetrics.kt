package com.geomind.app.service

/**
 * 按「机型 × 来源」记录的通知捕获实测统计（直接支撑 Phase 4 分子/分母报表）
 */
data class NotificationSourceMetrics(
    val deviceModel: String,
    val sourceName: String,
    val receivedCount: Int = 0,
    val completeBodyCount: Int = 0,
    val emptyShellCount: Int = 0,
    val truncatedCount: Int = 0,
    val queueFullCount: Int = 0,
    val totalLatencyMs: Long = 0L
) {
    val avgLatencyMs: Long
        get() = (completeBodyCount - queueFullCount).let { parsed -> if (parsed > 0) totalLatencyMs / parsed else 0L }
}
