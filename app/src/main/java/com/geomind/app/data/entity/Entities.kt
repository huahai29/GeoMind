package com.geomind.app.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

@Entity(tableName = "share_import_sessions")
data class ShareImportSession(
    @PrimaryKey val id: String,
    val source: String,
    val sharedText: String?,
    val imageUris: String?,
    val createdAt: Long,
    val processed: Boolean = false
)

@Entity(
    tableName = "share_import_drafts",
    foreignKeys = [ForeignKey(entity = ShareImportSession::class, parentColumns = ["id"],
        childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sessionId")]
)
data class ShareImportDraft(
    @PrimaryKey val id: String,
    val sessionId: String,
    val payload: String
)

@Entity(tableName = "notification_inbox")
data class NotificationInboxEntry(
    @PrimaryKey val id: String,
    val packageName: String,
    val notificationTitle: String,
    val receivedAt: Long,
    val payload: String?,
    val conversationKey: String? = null
)

@Entity(tableName = "pending_reminder_changes")
data class ReminderChange(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val oldRequestCode: Int?
)

enum class TaskCategory(val label: String) {
    CLASS_VENUE("调课/场地"),
    DELIVERY("快递取件"),
    STUDY("课业DDL"),
    BILL("账单防反薅"),
    LIFE("体测/日常")
}

enum class SourceType(val label: String) {
    MANUAL("手动创建"),
    SHARE_OCR("截屏/文本导入"),
    SHARE_TEXT("文本导入"),
    NOTIFICATION("通知栏感知")
}

/** 这里只记录系统已接收或超过补偿窗口，不代表硬件发声。 */
enum class ReminderResolution { SUBMITTED, MISSED }

enum class UserFeedbackAction {
    ACCEPTED,
    EDITED,
    IGNORED
}

/**
 * 表 1：事项清单主表
 * 关键字段：
 * - sourceTimestampMillis：最新生效消息的原始时间戳（用于防旧截图倒覆盖新安排）
 * - alarmRequestCode：对应 AlarmManager 的唯一请求码（改期确认后凭此彻底撤销旧闹钟）
 */
@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val detail: String = "",
    val category: TaskCategory = TaskCategory.LIFE,
    val sourceType: SourceType = SourceType.MANUAL,
    val sourceApp: String? = null,
    val sourceQuote: String? = null,
    val sourceTimestampMillis: Long = System.currentTimeMillis(),
    val deadlineMillis: Long? = null,
    val remindAtMillis: Long? = null,
    val alarmRequestCode: Int = (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
    val placeId: Long? = null,
    val placeKeyword: String? = null,
    val version: Int = 1,
    val isCompleted: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis(),
    // 取消不是普通「已完成」；用于本机重放保护，用户手动恢复时清除。
    val cancelledAtMillis: Long? = null,
    // 小睡只改本次触发，不改原来的提前量。与可清空的诊断记录分别持久化。
    val snoozedFromMillis: Long? = null,
    val reminderResolution: ReminderResolution? = null
) {
    companion object {
        // 兼容现有非空 Room 列；缺少发送时间时不能拿导入时间作为版本水位。
        const val UNKNOWN_SOURCE_TIMESTAMP = Long.MIN_VALUE
    }
}

/**
 * 表 2：事项变更历史表（核心差异化：多源变更追踪与原文证据审计）
 */
@Entity(
    tableName = "task_revisions",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("taskId"), Index(value = ["taskId", "version"], unique = true)]
)
data class TaskRevisionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val version: Int,
    val changeSummary: String,
    val oldSnapshotJson: String,
    val newSnapshotJson: String,
    val evidenceQuote: String,
    val sourceApp: String,
    val confirmedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "legacy_task_revisions", foreignKeys = [
    ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("taskId")])
data class LegacyTaskRevision(
    @PrimaryKey val id: Long,
    val taskId: Long,
    val version: Int,
    val changeSummary: String,
    val oldSnapshotJson: String,
    val newSnapshotJson: String,
    val evidenceQuote: String,
    val sourceApp: String,
    val confirmedAtMillis: Long
)

@Entity(tableName = "task_write_receipts")
data class TaskWriteReceipt(
    @PrimaryKey val operationId: String,
    val taskId: Long?,
    val taskVersion: Int?
)

/**
 * 表 3：常用校园地点与地理围栏表
 */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val aliases: String = "",
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float = 100f,
    val closeHour: Int? = null,
    val isCommonDestination: Boolean = false
)

/**
 * 表 4：隐私感知审计与降噪反馈表
 */
@Entity(tableName = "capture_logs")
data class CaptureLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourcePkg: String,
    val maskedSnippet: String,
    val routeLayer: String, // "L1_LOCAL" or "L2_DEEPSEEK"
    val userAction: UserFeedbackAction = UserFeedbackAction.ACCEPTED,
    val timestamp: Long = System.currentTimeMillis()
)

class GeoMindConverters {
    @TypeConverter
    fun fromCategory(value: TaskCategory): String = value.name

    @TypeConverter
    fun toCategory(value: String): TaskCategory =
        runCatching { TaskCategory.valueOf(value) }.getOrDefault(TaskCategory.LIFE)

    @TypeConverter
    fun fromSourceType(value: SourceType): String = value.name

    @TypeConverter
    fun toSourceType(value: String): SourceType =
        runCatching { SourceType.valueOf(value) }.getOrDefault(SourceType.MANUAL)

    @TypeConverter
    fun fromFeedback(value: UserFeedbackAction): String = value.name

    @TypeConverter
    fun toFeedback(value: String): UserFeedbackAction =
        runCatching { UserFeedbackAction.valueOf(value) }.getOrDefault(UserFeedbackAction.ACCEPTED)
}
