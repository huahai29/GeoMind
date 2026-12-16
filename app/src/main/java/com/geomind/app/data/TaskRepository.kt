package com.geomind.app.data

import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskWrite
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.engine.TaskUpdateResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal class TaskRepository(private val db: GeoMindDatabase) {
    private val taskDao = db.taskDao()
    private val revisionDao = db.taskRevisionDao()
    private val placeDao = db.placeDao()
    private val logDao = db.captureLogDao()
    private val receiptDao = db.taskWriteReceiptDao()
    private val inbox = db.notificationInboxDao()
    private val shareImports = db.shareImportDao()

    fun observeTasks() = taskDao.observeAllTasks()
    fun observePlaces() = placeDao.observeAllPlaces()
    fun observeRecentRevisions() = revisionDao.observeRecentRevisions()
    fun observeTask(id: Long) = taskDao.observeTask(id)
    suspend fun activeTasks() = taskDao.getActiveTasks()
    suspend fun allPlaces() = placeDao.getAllPlaces()

    suspend fun clearData(clearSettings: () -> Unit) {
        db.withTransaction {
            clearSettings()
            inbox.clear()
            shareImports.clear()
            taskDao.getActiveTasks().forEach { db.recordReminderChange(it, null) }
            taskDao.clearAll()
            placeDao.clearAll()
            revisionDao.clearAll()
            db.openHelper.writableDatabase.execSQL("DELETE FROM legacy_task_revisions")
            logDao.clearAll()
            receiptDao.clearAll()
        }
    }

    suspend fun writeTaskRevision(
        old: TaskEntity, result: TaskUpdateResult, evidence: String, source: String,
        operationId: String = UUID.randomUUID().toString()
    ) {
        val updated = result.updatedTask
        db.saveTaskWithRevision(
            TaskWrite(old.id, old.version, operationId),
            updated,
            TaskRevisionEntity(
                taskId = updated.id,
                version = updated.version,
                changeSummary = result.changeSummary,
                oldSnapshotJson = revisionSnapshot(old),
                newSnapshotJson = revisionSnapshot(updated),
                evidenceQuote = evidence,
                sourceApp = source
            )
        )
    }

    private fun revisionSnapshot(task: TaskEntity): String =
        "标题:${task.title} | 地点:${task.placeKeyword ?: "-"} | 时间:${formatTime(task.deadlineMillis)} | 提醒:${formatTime(task.remindAtMillis)} | 要求:${task.detail}"

    private fun formatTime(millis: Long?): String {
        if (millis == null) return "待核对"
        return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))
    }
}
