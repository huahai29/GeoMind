package com.geomind.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.ReminderResolution
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.data.entity.ReminderChange
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.data.entity.ShareImportDraft
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE id = :id")
    fun observeTask(id: Long): Flow<TaskEntity?>
    @Query("SELECT * FROM tasks ORDER BY isCompleted ASC, COALESCE(deadlineMillis, 9223372036854775807) ASC, updatedAtMillis DESC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isCompleted = 0")
    suspend fun getActiveTasks(): List<TaskEntity>

    // 仅提议关联查最近 30 天的取消标记；路线、提醒和云端输入都不需要这些历史。
    @Query("SELECT * FROM tasks WHERE isCompleted = 0 OR cancelledAtMillis >= :since")
    suspend fun getProposalTasks(since: Long = System.currentTimeMillis() - 30 * 86_400_000L): List<TaskEntity>

    @Query("""UPDATE tasks SET reminderResolution = :resolution
        WHERE id = :id AND version = :version AND alarmRequestCode = :code
        AND remindAtMillis = :planned AND isCompleted = 0 AND reminderResolution IS NULL""")
    suspend fun resolveReminder(id: Long, version: Int, code: Int, planned: Long, resolution: ReminderResolution): Int

    @Query("SELECT * FROM tasks WHERE placeId = :placeId")
    suspend fun getTasksAtPlace(placeId: Long): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: Long): TaskEntity?

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    fun observeById(taskId: Long): Flow<TaskEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: TaskEntity): Long

    @Update
    suspend fun update(task: TaskEntity): Int

    @Delete
    suspend fun delete(task: TaskEntity)

    @Query("DELETE FROM tasks")
    suspend fun clearAll()
}

@Dao
interface TaskRevisionDao {
    @Query("""SELECT * FROM task_revisions WHERE taskId = :taskId
        UNION ALL SELECT * FROM legacy_task_revisions WHERE taskId = :taskId
        ORDER BY version DESC, confirmedAtMillis DESC, id DESC""")
    fun observeRevisionsForTask(taskId: Long): Flow<List<TaskRevisionEntity>>

    @Query("""SELECT * FROM task_revisions UNION ALL SELECT * FROM legacy_task_revisions
        ORDER BY confirmedAtMillis DESC, id DESC LIMIT 30""")
    fun observeRecentRevisions(): Flow<List<TaskRevisionEntity>>

    @Insert
    suspend fun insert(revision: TaskRevisionEntity): Long

    @Query("DELETE FROM task_revisions")
    suspend fun clearAll()
}

@Dao
interface TaskWriteReceiptDao {
    @Query("SELECT * FROM task_write_receipts WHERE operationId = :operationId")
    suspend fun get(operationId: String): TaskWriteReceipt?

    @Insert
    suspend fun insert(receipt: TaskWriteReceipt)

    @Query("DELETE FROM task_write_receipts")
    suspend fun clearAll()
}

@Dao
interface ReminderChangeDao {
    @Insert
    suspend fun insert(change: ReminderChange)

    @Query("SELECT DISTINCT taskId FROM pending_reminder_changes")
    fun observePendingTaskIds(): Flow<List<Long>>

    @Query("SELECT id FROM pending_reminder_changes ORDER BY id")
    suspend fun pendingIds(): List<Long>

    @Query("SELECT taskId FROM pending_reminder_changes GROUP BY taskId ORDER BY MIN(id)")
    suspend fun pendingTaskIds(): List<Long>

    @Query("SELECT * FROM pending_reminder_changes WHERE taskId = :taskId ORDER BY id")
    suspend fun forTask(taskId: Long): List<ReminderChange>

    @Query("DELETE FROM pending_reminder_changes WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: Long)
}

@Dao
interface PlaceDao {
    @Query("DELETE FROM places")
    suspend fun clearAll()

    @Query("SELECT * FROM places ORDER BY isCommonDestination DESC, id ASC")
    fun observeAllPlaces(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM places")
    suspend fun getAllPlaces(): List<PlaceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(place: PlaceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(places: List<PlaceEntity>)

    @Query("UPDATE places SET latitude = :latitude, longitude = :longitude WHERE id = :placeId")
    suspend fun updateCoordinates(placeId: Long, latitude: Double, longitude: Double): Int

    @Delete
    suspend fun delete(place: PlaceEntity)
}

@Dao
interface ShareImportDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(session: ShareImportSession): Long

    @Query("SELECT * FROM share_import_sessions WHERE processed = 0 ORDER BY createdAt, id LIMIT 1")
    suspend fun next(): ShareImportSession?

    @Query("UPDATE share_import_sessions SET processed = 1, sharedText = NULL, imageUris = NULL WHERE id = :id AND processed = 0")
    suspend fun complete(id: String): Int

    @Insert
    suspend fun insertDrafts(drafts: List<ShareImportDraft>)

    @Query("SELECT * FROM share_import_drafts ORDER BY rowid")
    fun observeDrafts(): Flow<List<ShareImportDraft>>

    @Query("SELECT * FROM share_import_drafts ORDER BY rowid")
    suspend fun drafts(): List<ShareImportDraft>

    @Query("DELETE FROM share_import_drafts WHERE id = :id")
    suspend fun consume(id: String): Int

    @Query("DELETE FROM share_import_sessions")
    suspend fun clear()

    @Query("""DELETE FROM share_import_sessions WHERE processed = 1
        AND id NOT IN (SELECT sessionId FROM share_import_drafts)
        AND id NOT IN (SELECT id FROM share_import_sessions WHERE processed = 1 ORDER BY createdAt DESC, id DESC LIMIT 200)""")
    suspend fun trimCompleted()
}

@Dao
interface NotificationInboxDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: NotificationInboxEntry): Long

    @Query("SELECT * FROM notification_inbox WHERE payload IS NOT NULL ORDER BY receivedAt, id")
    fun observePending(): Flow<List<NotificationInboxEntry>>

    @Query("SELECT * FROM notification_inbox WHERE payload IS NOT NULL")
    suspend fun pending(): List<NotificationInboxEntry>

    @Query("SELECT EXISTS(SELECT 1 FROM notification_inbox WHERE id = :id AND payload IS NOT NULL)")
    suspend fun containsPending(id: String): Boolean

    @Query("UPDATE notification_inbox SET payload = NULL, notificationTitle = '', conversationKey = NULL WHERE id = :id")
    suspend fun consume(id: String)

    @Query("DELETE FROM notification_inbox WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM notification_inbox WHERE receivedAt < :cutoff OR id NOT IN (SELECT id FROM notification_inbox ORDER BY receivedAt DESC, id DESC LIMIT 200)")
    suspend fun prune(cutoff: Long)

    @Query("DELETE FROM notification_inbox")
    suspend fun clear()
}

@Dao
interface CaptureLogDao {
    @Query("SELECT * FROM capture_logs ORDER BY timestamp DESC LIMIT 50")
    fun observeLogs(): Flow<List<CaptureLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: CaptureLogEntity): Long

    @Query("DELETE FROM capture_logs WHERE timestamp < :cutoff OR id NOT IN (SELECT id FROM capture_logs ORDER BY timestamp DESC, id DESC LIMIT 200)")
    suspend fun prune(cutoff: Long)

    @Query("DELETE FROM capture_logs")
    suspend fun clearAll()
}
