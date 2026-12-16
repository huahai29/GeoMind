package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.service.TaskReminderScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.lifecycle.HiltViewModel
internal class TaskViewModel @javax.inject.Inject constructor(private val session: ActivitySession) : AndroidViewModel(session.application) {
    private val db = session.db
    private val repository = session.repository
    private val taskWrites = session.taskWrites
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _selectedDestinationId = session._selectedDestinationId
    private val taskDao = db.taskDao()
    private val placeDao = db.placeDao()
    private val receiptDao = db.taskWriteReceiptDao()
    val recentRevisions: StateFlow<List<TaskRevisionEntity>> = repository.observeRecentRevisions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val addDialogOpen = androidx.compose.runtime.mutableStateOf(false)
    private val _savingManual = MutableStateFlow(false)
    val savingManual = _savingManual.asStateFlow()
    fun observeEditTarget(id: Long) = repository.observeTask(id)

    fun shareEditTargetDeleted() {
        _toastMessage.value = "事项已删除，编辑已关闭"
    }

    fun loadCampusDemo() {
        viewModelScope.launch {
            taskWrites.withLock {
                val selection = db.withTransaction {
                    if (repository.allPlaces().isNotEmpty()) return@withTransaction null
                    insertCampusDemo()
                }
                if (selection == null) {
                    _toastMessage.value = "已有校园地点，已保留当前数据"
                    return@withLock
                }
                val (taskIds, destinationId) = selection
                _selectedTaskIds.value = taskIds
                _selectedDestinationId.value = destinationId
                _toastMessage.value = "已加载厦大翔安校区演示数据"
                session.refreshRequests.trySend(Unit)
            }
        }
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

    /**
     * 手动新建事项清单（默认不设闹钟，仅当用户通过滚轮主动选择 customRemindAtMillis 时注册定时提醒）
     */
    fun addManualTask(
        title: String,
        detail: String,
        category: TaskCategory,
        placeId: Long?,
        placeKeywordOverride: String? = null,
        deadlineHoursFromNow: Int? = null,
        customRemindAtMillis: Long? = null,
        onSaved: () -> Unit
    ) {
        if (title.isBlank() || !_savingManual.compareAndSet(false, true)) return
        viewModelScope.launch {
            var committed = false
            try {
                taskWrites.withLock {
                    val now = System.currentTimeMillis()
                    if (customRemindAtMillis != null && customRemindAtMillis <= now) {
                        _toastMessage.value = "闹钟时间已过，请重新选择或关闭闹钟"
                        return@withLock
                    }
                    val allPlaces = repository.allPlaces()
                    val selectedPlace = placeId?.let { id -> allPlaces.firstOrNull { it.id == id } }
                    val trimmedCustomPlace = placeKeywordOverride?.trim()?.takeIf { it.isNotEmpty() }
                    val matchedCustomPlace = if (selectedPlace == null && trimmedCustomPlace != null) {
                        TaskUpdateEngine.matchKnownPlace(trimmedCustomPlace, allPlaces)
                    } else {
                        null
                    }
                    val resolvedPlace = selectedPlace ?: matchedCustomPlace
                    val resolvedPlaceKeyword = resolvedPlace?.name ?: trimmedCustomPlace

                    val remindAt = customRemindAtMillis
                    val deadline = when {
                        deadlineHoursFromNow != null && deadlineHoursFromNow > 0 -> now + deadlineHoursFromNow * 3600_000L
                        else -> null
                    }
                    val reqCode = TaskUpdateEngine.nextAlarmRequestCode(0, title.hashCode().toLong(), 1, now)

                    val entity = TaskEntity(
                        title = title.trim(),
                        detail = detail.trim(),
                        category = category,
                        sourceType = SourceType.MANUAL,
                        sourceTimestampMillis = now,
                        deadlineMillis = deadline,
                        remindAtMillis = remindAt,
                        alarmRequestCode = reqCode,
                        placeId = resolvedPlace?.id,
                        placeKeyword = resolvedPlaceKeyword
                    )
                    db.insertTaskWithReminder(entity)
                    committed = true
                    addDialogOpen.value = false
                    if (remindAt != null) {
                        val synced = TaskReminderScheduler.reconcilePendingReminders(getApplication())
                        _toastMessage.value = if (synced) "已新建并设置闹钟（${SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(remindAt))}）"
                            else "已新建事项，闹钟待同步"
                    } else {
                        _toastMessage.value = "已加入事项清单（未设闹钟）"
                    }
                    onSaved()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _toastMessage.value = if (committed) "事项已保存，请核对提醒设置" else "保存失败，输入已保留，请重试"
            } finally {
                _savingManual.value = false
            }
        }
    }

    /**
     * 手动编辑事项（支持编辑/新建/关闭闹钟、只改教室保留原提醒并重挂、改到未建档楼清旧绑定）：
     * - newRemindAtMillis == null 表示关闭/不设闹钟，并彻底撤销旧闹钟；
     * - 仅改教室且保留闹钟时，按新 version 重挂仍在未来的闹钟。
     */
    fun editTask(
        task: TaskEntity,
        newTitle: String,
        newDetail: String,
        newPlaceKeyword: String?,
        explicitPlaceId: Long?,
        newRemindAtMillis: Long?,
        operationId: String,
        onConflict: (TaskEntity) -> Unit,
        onFinished: () -> Unit,
        onSaved: () -> Unit
    ) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    if (newRemindAtMillis != task.remindAtMillis &&
                        newRemindAtMillis != null && newRemindAtMillis <= System.currentTimeMillis()) {
                        _toastMessage.value = "闹钟已过期，请重新选择或关闭闹钟"
                        return@withLock
                    }
                    var conflict: TaskEntity? = null
                    val result = db.withTransaction {
                        if (receiptDao.get(operationId) != null) return@withTransaction null
                        val latest = taskDao.getById(task.id) ?: return@withTransaction null
                        if (latest != task) {
                            conflict = latest
                            return@withTransaction null
                        }
                        val allPlaces = repository.allPlaces()
                        if (explicitPlaceId != null && allPlaces.none { it.id == explicitPlaceId }) {
                            _toastMessage.value = "所选地点已删除，请重新选择"
                            return@withTransaction null
                        }
                        if (newPlaceKeyword != latest.placeKeyword && explicitPlaceId == null &&
                            TaskUpdateEngine.placeCandidates(newPlaceKeyword, allPlaces).size > 1) {
                            _toastMessage.value = "有多个同名地点，请选择具体地点"
                            return@withTransaction null
                        }
                        val update = TaskUpdateEngine.applyManualEdit(
                            old = latest,
                            newTitle = newTitle,
                            newDetail = newDetail,
                            newPlaceKeyword = newPlaceKeyword,
                            explicitPlaceId = explicitPlaceId,
                            newRemindAtMillis = newRemindAtMillis,
                            knownPlaces = allPlaces,
                            nowMillis = System.currentTimeMillis()
                        )
                        repository.writeTaskRevision(latest, update, "手动编辑：${update.changeSummary}", "手动修改", operationId)
                        update
                    }
                    if (result == null) {
                        if (receiptDao.get(operationId) != null) onSaved()
                        else if (conflict != null) {
                            onConflict(requireNotNull(conflict))
                            _toastMessage.value = "已保留草稿，请核对最新版本后再保存"
                        } else if (taskDao.getById(task.id) == null) {
                            _toastMessage.value = "事项已删除，草稿尚未写入"
                        }
                        return@withLock
                    }
                    onSaved()
                    session.syncTaskReminder(result)
                    _toastMessage.value = "已更新至 v${result.updatedTask.version}" +
                        if (result.placeBindingCleared) "，新地点待选点" else ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _toastMessage.value = "编辑事项时出错，请核对事项与提醒状态"
                } finally {
                    onFinished()
                }
            }
        }
    }

    /**
     * 勾选完成/取消完成（完成后自动撤销对应闹钟）
     */
    fun toggleTaskCompleted(task: TaskEntity, onSaved: (TaskEntity) -> Unit = {}) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    val result = db.withTransaction {
                        val latest = taskDao.getById(task.id)
                        if (latest != task) return@withTransaction null
                        val change = TaskUpdateEngine.toggleCompletion(task, System.currentTimeMillis())
                        repository.writeTaskRevision(task, change, change.changeSummary, "清单操作")
                        change
                    }
                    if (result == null) {
                        _toastMessage.value = "事项已有变化，请核对后再操作"
                        return@withLock
                    }
                    if (result.updatedTask.isCompleted) _selectedTaskIds.value -= task.id
                    onSaved(result.updatedTask)
                    session.syncTaskReminder(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "操作异常，请核对事项和提醒状态"
                }
            }
        }
    }

    fun deleteTask(task: TaskEntity) {
        viewModelScope.launch {
            taskWrites.withLock {
                val deleted = db.withTransaction {
                    val latest = taskDao.getById(task.id) ?: return@withTransaction null
                    if (latest != task) return@withTransaction null
                    taskDao.delete(latest)
                    db.recordReminderChange(latest, null)
                    latest
                }
                if (deleted == null) {
                    _toastMessage.value = "事项已变更或删除，请核对后重试"
                    return@withLock
                }
                session.reconcileTaskReminders()
                _selectedTaskIds.value = _selectedTaskIds.value - deleted.id
            }
        }
    }

}
