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
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.data.entity.ReminderChange
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY isCompleted ASC, COALESCE(deadlineMillis, 9223372036854775807) ASC, updatedAtMillis DESC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isCompleted = 0")
    suspend fun getActiveTasks(): List<TaskEntity>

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

    @Query("SELECT id FROM pending_reminder_changes ORDER BY id")
    suspend fun pendingIds(): List<Long>

    @Query("SELECT * FROM pending_reminder_changes WHERE id = :id")
    suspend fun get(id: Long): ReminderChange?

    @Query("DELETE FROM pending_reminder_changes WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface PlaceDao {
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
interface CaptureLogDao {
    @Query("SELECT * FROM capture_logs ORDER BY timestamp DESC LIMIT 50")
    fun observeLogs(): Flow<List<CaptureLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: CaptureLogEntity): Long

    @Query("DELETE FROM capture_logs")
    suspend fun clearAll()
}
