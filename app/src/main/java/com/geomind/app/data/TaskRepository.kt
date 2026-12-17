package com.geomind.app.data

import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskWrite
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.TaskUpdateResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal class TaskRepository @javax.inject.Inject constructor(private val db: GeoMindDatabase) {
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
    fun observePendingTaskIds() = db.reminderChangeDao().observePendingTaskIds()
    suspend fun proposalTasks() = taskDao.getProposalTasks()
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

    suspend fun insertWithReminder(task: TaskEntity) = db.insertTaskWithReminder(task)
    suspend fun hasReceipt(operationId: String) = receiptDao.get(operationId) != null
    suspend fun findTask(id: Long) = taskDao.getById(id)
    suspend fun correctPlace(id: Long, latitude: Double, longitude: Double) =
        placeDao.updateCoordinates(id, latitude, longitude)

    fun observeLogs() = logDao.observeLogs()
    fun observeTraces() = db.reminderTraceDao().observe()
    suspend fun clearLogs() = logDao.clearAll()

    suspend fun loadCampusDemo() = db.withTransaction {
        if (allPlaces().isNotEmpty()) return@withTransaction null
        insertCampusDemo()
    }


    private suspend fun insertCampusDemo(): Pair<Set<Long>, Long> {
        // 校园 POI 坐标从 WGS-84 转为高德地图所用的 GCJ-02。
        // https://www.openstreetmap.org/way/935741263
        val library = PlaceEntity(
            name = "德旺图书馆",
            aliases = "德旺,图书馆,还书",
            latitude = 24.605464,
            longitude = 118.311413
        )
        // https://www.openstreetmap.org/node/13457523158
        val kunluan = PlaceEntity(
            name = "坤銮楼",
            aliases = "国际中文教育学院,海外教育学院",
            latitude = 24.606106,
            longitude = 118.312765,
            isCommonDestination = true
        )
        // https://www.openstreetmap.org/way/935730238
        val imaging = PlaceEntity(
            name = "分子影像大楼",
            aliases = "分子影像楼",
            latitude = 24.607045,
            longitude = 118.306526
        )
        val libraryId = placeDao.insert(library)
        val kunluanId = placeDao.insert(kunluan)
        val imagingId = placeDao.insert(imaging)

        val returnBookId = taskDao.insert(
            TaskEntity(
                title = "归还借阅图书",
                detail = "演示待办",
                category = TaskCategory.LIFE,
                placeId = libraryId,
                placeKeyword = library.name
            )
        )
        val collectMaterialsId = taskDao.insert(
            TaskEntity(
                title = "取课程资料",
                detail = "演示待办",
                category = TaskCategory.STUDY,
                placeId = imagingId,
                placeKeyword = imaging.name
            )
        )
        return setOf(returnBookId, collectMaterialsId) to kunluanId
    }

    suspend fun toggle(task: TaskEntity) = db.withTransaction {
        val latest = taskDao.getById(task.id)
        if (latest != task) return@withTransaction null
        val change = TaskUpdateEngine.toggleCompletion(task, System.currentTimeMillis())
        writeTaskRevision(task, change, change.changeSummary, "清单操作")
        change
    }

    suspend fun delete(task: TaskEntity) = db.withTransaction {
        val latest = taskDao.getById(task.id) ?: return@withTransaction null
        if (latest != task) return@withTransaction null
        taskDao.delete(latest)
        db.recordReminderChange(latest, null)
        latest
    }

    suspend fun edit(
        task: TaskEntity,
        newTitle: String,
        newDetail: String,
        newPlaceKeyword: String?,
        explicitPlaceId: Long?,
        newRemindAtMillis: Long?,
        operationId: String,
        newDeadlineMillis: Long?,
        onConflict: (TaskEntity) -> Unit,
        onInvalid: (String) -> Unit
    ) = db.withTransaction {
        if (receiptDao.get(operationId) != null) return@withTransaction null
        val latest = taskDao.getById(task.id) ?: return@withTransaction null
        if (latest != task) {
            onConflict(latest)
            return@withTransaction null
        }
        val allPlaces = allPlaces()
        if (explicitPlaceId != null && allPlaces.none { it.id == explicitPlaceId }) {
            onInvalid("所选地点已删除，请重新选择")
            return@withTransaction null
        }
        if (newPlaceKeyword != latest.placeKeyword && explicitPlaceId == null &&
            TaskUpdateEngine.placeCandidates(newPlaceKeyword, allPlaces).size > 1) {
            onInvalid("有多个同名地点，请选择具体地点")
            return@withTransaction null
        }
        val update = TaskUpdateEngine.applyManualEdit(
            old = latest,
            newTitle = newTitle,
            newDetail = newDetail,
            newPlaceKeyword = newPlaceKeyword,
            explicitPlaceId = explicitPlaceId,
            newRemindAtMillis = newRemindAtMillis,
            newDeadlineMillis = newDeadlineMillis,
            knownPlaces = allPlaces,
            nowMillis = System.currentTimeMillis()
        )
        writeTaskRevision(latest, update, "手动编辑：${update.changeSummary}", "手动修改", operationId)
        update
    }

    suspend fun bindPlace(
        targetTask: TaskEntity?,
        trimmed: String,
        latitude: Double,
        longitude: Double,
        closeHour: Int?,
        isCommonDestination: Boolean,
        operationId: String,
        onConflict: (TaskEntity) -> Unit
    ) = db.withTransaction {
        if (receiptDao.get(operationId) != null) return@withTransaction null
        val current = if (targetTask != null) {
            val task = taskDao.getById(targetTask.id)
            if (task == null || task.isCompleted) return@withTransaction null
            if (task != targetTask) {
                onConflict(task)
                return@withTransaction null
            }
            task
        } else null
        val place = PlaceEntity(
            name = trimmed,
            aliases = trimmed,
            latitude = latitude,
            longitude = longitude,
            radiusMeters = 100f,
            closeHour = closeHour,
            isCommonDestination = isCommonDestination
        )
        val savedPlace = place.copy(id = placeDao.insert(place))
        val updated = if (current == null) {
            receiptDao.insert(TaskWriteReceipt(operationId, null, null))
            null
        } else {
            val update = TaskUpdateEngine.applyManualEdit(
                old = current,
                explicitPlaceId = savedPlace.id,
                knownPlaces = listOf(savedPlace),
                nowMillis = System.currentTimeMillis()
            )
            writeTaskRevision(current, update, "地图选点：$trimmed", "手动修改", operationId)
            update
        }
        savedPlace.id to updated
    }

    suspend fun deletePlace(place: PlaceEntity) = db.withTransaction {
        val boundTasks = taskDao.getTasksAtPlace(place.id)
        val now = System.currentTimeMillis()
        for (task in boundTasks) {
            val change = TaskUpdateEngine.applyManualEdit(
                old = task,
                newPlaceKeyword = null,
                knownPlaces = emptyList(),
                nowMillis = now
            )
            val unbound = change.copy(
                updatedTask = change.updatedTask.copy(
                    detail = task.detail,
                    placeKeyword = task.placeKeyword?.takeIf { it.isNotBlank() } ?: place.name
                ),
                changeSummary = "删除地点，解除地点绑定"
            )
            writeTaskRevision(task, unbound, unbound.changeSummary, "管理地点")
        }
        placeDao.delete(place)
        boundTasks.map { it.id }.toSet()
    }
}
