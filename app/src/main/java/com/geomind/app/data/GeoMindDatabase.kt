package com.geomind.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.geomind.app.data.dao.CaptureLogDao
import com.geomind.app.data.dao.PlaceDao
import com.geomind.app.data.dao.TaskDao
import com.geomind.app.data.dao.TaskRevisionDao
import com.geomind.app.data.dao.TaskWriteReceiptDao
import com.geomind.app.data.dao.ReminderChangeDao
import com.geomind.app.data.dao.NotificationInboxDao
import com.geomind.app.data.dao.ShareImportDao
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.GeoMindConverters
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.ReminderResolution
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.ReminderWindow
import com.geomind.app.engine.reminderWindow
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.LegacyTaskRevision
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.data.entity.ReminderChange
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.data.entity.ShareImportDraft

internal data class TaskWrite(val taskId: Long, val expectedVersion: Int, val operationId: String)
internal class TaskWriteConflict : IllegalStateException("Task version changed")

@Database(
    entities = [
        TaskEntity::class,
        TaskRevisionEntity::class,
        LegacyTaskRevision::class,
        TaskWriteReceipt::class,
        ReminderChange::class,
        NotificationInboxEntry::class,
        ShareImportSession::class,
        ShareImportDraft::class,
        PlaceEntity::class,
        CaptureLogEntity::class,
        ReminderTrace::class
    ],
    version = 7,
    exportSchema = false
)
@TypeConverters(GeoMindConverters::class)
abstract class GeoMindDatabase : RoomDatabase() {
    abstract fun reminderTraceDao(): ReminderTraceDao
    abstract fun taskDao(): TaskDao
    abstract fun taskRevisionDao(): TaskRevisionDao
    abstract fun placeDao(): PlaceDao
    abstract fun captureLogDao(): CaptureLogDao
    abstract fun taskWriteReceiptDao(): TaskWriteReceiptDao
    abstract fun reminderChangeDao(): ReminderChangeDao
    abstract fun notificationInboxDao(): NotificationInboxDao
    abstract fun shareImportDao(): ShareImportDao

    internal suspend fun insertTaskWithReminder(task: TaskEntity): Long = withTransaction {
        val id = taskDao().insert(task)
        recordReminderChange(null, task.copy(id = id))
        id
    }

    internal suspend fun recordReminderChange(previous: TaskEntity?, current: TaskEntity?) {
        if (previous?.remindAtMillis == null && current?.remindAtMillis == null) return
        reminderChangeDao().insert(ReminderChange(
            taskId = (current ?: requireNotNull(previous)).id,
            oldRequestCode = previous?.alarmRequestCode?.takeIf { previous.remindAtMillis != null }
        ))
    }

    /** 启动、重启、升级、恢复授权共用同一持久化队列。已有的旧请求码不能被覆盖。 */
    internal suspend fun enqueueActiveReminders(nowMillis: Long): List<Long> = withTransaction {
        val queued = reminderChangeDao().pendingTaskIds().toSet()
        val active = taskDao().getActiveTasks()
        for (task in active) {
            if (task.id !in queued && task.reminderWindow(nowMillis) == ReminderWindow.FUTURE)
                recordReminderChange(null, task)
        }
        active.map { it.id }
    }

    internal suspend fun applyPendingReminderChanges(
        cancel: (Int, Long) -> Unit,
        schedule: (TaskEntity) -> Unit,
        onFailure: (RuntimeException) -> Unit
    ) = drainReminderQueue(0L, cancel, schedule, {}, onFailure)

    /** 与系统提交处于同一 Room 事务中；提交抛错则回滚认领。诊断清空不影响此标记。 */
    internal suspend fun resolveReminder(payload: ScheduledReminderPayload, result: ReminderResolution): Boolean =
        taskDao().resolveReminder(payload.taskId, payload.expectedVersion, payload.expectedRequestCode,
            payload.expectedRemindAtMillis, result) == 1

    internal suspend fun drainReminderQueue(
        nowMillis: Long,
        cancel: (Int, Long) -> Unit,
        schedule: (TaskEntity) -> Unit,
        missed: (TaskEntity) -> Unit,
        onFailure: (RuntimeException) -> Unit
    ) {
        val pending = reminderChangeDao()
        for (taskId in pending.pendingTaskIds()) {
            try {
                withTransaction {
                    // 多次编辑合并为一次调度；任一步失败时保留整组，按最新版本幂等重试。
                    val changes = pending.forTask(taskId)
                    if (changes.isEmpty()) return@withTransaction
                    val current = taskDao().getById(taskId)
                    changes.mapNotNull { it.oldRequestCode }.distinct().forEach { cancel(it, taskId) }
                    if (current != null) when (current.reminderWindow(nowMillis)) {
                        ReminderWindow.INACTIVE -> Unit
                        ReminderWindow.FUTURE, ReminderWindow.CATCH_UP -> schedule(current)
                        ReminderWindow.MISSED -> {
                            val payload = ScheduledReminderPayload(current.id, current.version,
                                requireNotNull(current.remindAtMillis), current.alarmRequestCode)
                            if (resolveReminder(payload, ReminderResolution.MISSED)) missed(current)
                        }
                    }
                    pending.deleteForTask(taskId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                onFailure(e)
            }
        }
    }

    internal suspend fun saveTaskWithRevision(write: TaskWrite, task: TaskEntity, revision: TaskRevisionEntity): Boolean = withTransaction {
        require(write.taskId == task.id && revision.taskId == task.id &&
            task.version == write.expectedVersion + 1 && revision.version == task.version && write.operationId.isNotBlank())
        taskWriteReceiptDao().get(write.operationId)?.let {
            require(it.taskId == task.id && it.taskVersion == task.version)
            return@withTransaction false
        }
        val previous = taskDao().getById(write.taskId) ?: throw TaskWriteConflict()
        if (previous.version != write.expectedVersion) throw TaskWriteConflict()
        if (taskDao().update(task) != 1) throw TaskWriteConflict()
        taskRevisionDao().insert(revision)
        taskWriteReceiptDao().insert(TaskWriteReceipt(write.operationId, task.id, task.version))
        recordReminderChange(previous, task)
        true
    }

    companion object {
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN cancelledAtMillis INTEGER")
                db.execSQL("ALTER TABLE tasks ADD COLUMN snoozedFromMillis INTEGER")
                db.execSQL("ALTER TABLE tasks ADD COLUMN reminderResolution TEXT")
                db.execSQL("ALTER TABLE notification_inbox ADD COLUMN conversationKey TEXT")
                // 升级只回填有明确记录的取消和已提交通知，不把普通完成或调度当成投递。
                db.execSQL("""UPDATE tasks SET cancelledAtMillis = updatedAtMillis
                    WHERE isCompleted = 1 AND EXISTS (SELECT 1 FROM task_revisions r
                    WHERE r.taskId = tasks.id AND r.version = tasks.version AND r.changeSummary LIKE '确认取消%')""")
                db.execSQL("""UPDATE tasks SET reminderResolution = 'SUBMITTED' WHERE EXISTS (
                    SELECT 1 FROM reminder_traces t WHERE t.taskId = tasks.id AND t.version = tasks.version
                    AND t.requestCode = tasks.alarmRequestCode AND t.planned = tasks.remindAtMillis
                    AND t.stage = '通知' AND t.result LIKE '已提交系统%')""")
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE reminder_traces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, instance TEXT NOT NULL,
                    taskId INTEGER NOT NULL, version INTEGER NOT NULL, requestCode INTEGER NOT NULL,
                    planned INTEGER NOT NULL, happened INTEGER NOT NULL, stage TEXT NOT NULL, result TEXT NOT NULL
                )""")
                db.execSQL("CREATE INDEX index_reminder_traces_instance ON reminder_traces(instance)")
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE share_import_sessions (
                    id TEXT NOT NULL PRIMARY KEY, source TEXT NOT NULL, sharedText TEXT, imageUris TEXT,
                    createdAt INTEGER NOT NULL, processed INTEGER NOT NULL
                )""")
                db.execSQL("""CREATE TABLE share_import_drafts (
                    id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, payload TEXT NOT NULL,
                    FOREIGN KEY(sessionId) REFERENCES share_import_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
                db.execSQL("CREATE INDEX index_share_import_drafts_sessionId ON share_import_drafts(sessionId)")
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE notification_inbox (
                    id TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL, notificationTitle TEXT NOT NULL,
                    receivedAt INTEGER NOT NULL, payload TEXT
                )""")
                db.execSQL("UPDATE capture_logs SET maskedSnippet = '', sourcePkg = '旧记录'")
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE pending_reminder_changes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, taskId INTEGER NOT NULL, oldRequestCode INTEGER
                )""")
            }
        }

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE legacy_task_revisions (
                    id INTEGER NOT NULL PRIMARY KEY, taskId INTEGER NOT NULL, version INTEGER NOT NULL,
                    changeSummary TEXT NOT NULL, oldSnapshotJson TEXT NOT NULL, newSnapshotJson TEXT NOT NULL,
                    evidenceQuote TEXT NOT NULL, sourceApp TEXT NOT NULL, confirmedAtMillis INTEGER NOT NULL,
                    FOREIGN KEY(taskId) REFERENCES tasks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
                db.execSQL("CREATE INDEX index_legacy_task_revisions_taskId ON legacy_task_revisions(taskId)")
                // 保留所有旧行，只在主表留下每个版本最新的记录，以便建立唯一约束。
                db.execSQL("""INSERT INTO legacy_task_revisions (
                        id, taskId, version, changeSummary, oldSnapshotJson, newSnapshotJson,
                        evidenceQuote, sourceApp, confirmedAtMillis
                    )
                    SELECT old.id, old.taskId, old.version, old.changeSummary, old.oldSnapshotJson, old.newSnapshotJson,
                        old.evidenceQuote, old.sourceApp, old.confirmedAtMillis FROM task_revisions old
                    WHERE EXISTS (
                        SELECT 1 FROM task_revisions newer
                        WHERE newer.taskId = old.taskId AND newer.version = old.version
                        AND (newer.confirmedAtMillis > old.confirmedAtMillis
                            OR (newer.confirmedAtMillis = old.confirmedAtMillis AND newer.id > old.id))
                    )""")
                db.execSQL("DELETE FROM task_revisions WHERE id IN (SELECT id FROM legacy_task_revisions)")
                db.execSQL("CREATE UNIQUE INDEX index_task_revisions_taskId_version ON task_revisions(taskId, version)")
                db.execSQL("""CREATE TABLE task_write_receipts (
                    operationId TEXT NOT NULL PRIMARY KEY, taskId INTEGER, taskVersion INTEGER
                )""")
            }
        }

        @Volatile
        private var INSTANCE: GeoMindDatabase? = null

        fun getInstance(context: Context): GeoMindDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GeoMindDatabase::class.java,
                    "geomind_local.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build().also { INSTANCE = it }
            }
        }
    }
}
