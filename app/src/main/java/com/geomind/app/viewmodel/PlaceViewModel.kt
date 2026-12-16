package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.engine.TaskUpdateEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.lifecycle.HiltViewModel
internal class PlaceViewModel @javax.inject.Inject constructor(private val session: ActivitySession) : AndroidViewModel(session.application) {
    private val db = session.db
    private val repository = session.repository
    private val taskWrites = session.taskWrites
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _selectedDestinationId = session._selectedDestinationId
    private val taskDao = db.taskDao()
    private val placeDao = db.placeDao()
    private val receiptDao = db.taskWriteReceiptDao()
    /**
     * Phase 3A：在高德底图选点建档，并立即绑定待办（解决「新地点待选点」并触发路线重算）
     */
    fun savePickedPlaceAndBindTask(
        targetTask: TaskEntity?,
        placeName: String,
        latitude: Double,
        longitude: Double,
        closeHour: Int?,
        isCommonDestination: Boolean,
        operationId: String,
        onConflict: (TaskEntity) -> Unit,
        onSaved: () -> Unit,
        onFinished: () -> Unit,
        selectAsDestination: Boolean = false
    ) {
        val trimmed = placeName.trim()
        if (trimmed.isEmpty() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            onFinished()
            return
        }
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    var conflict: TaskEntity? = null
                    val saved = db.withTransaction {
                        if (receiptDao.get(operationId) != null) return@withTransaction null
                        val current = if (targetTask != null) {
                            val task = taskDao.getById(targetTask.id)
                            if (task == null || task.isCompleted) return@withTransaction null
                            if (task != targetTask) {
                                conflict = task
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
                            repository.writeTaskRevision(current, update, "地图选点：$trimmed", "手动修改", operationId)
                            update
                        }
                        savedPlace.id to updated
                    }
                    if (receiptDao.get(operationId) == null) {
                        conflict?.let(onConflict)
                        _toastMessage.value = if (conflict == null) "目标事项已删除或完成"
                            else "事项已更新，已保留选点，请核对后再次保存"
                        return@withLock
                    }
                    if (selectAsDestination && saved != null) {
                        _selectedDestinationId.value = saved.first
                    }
                    onSaved()
                    saved?.second?.let {
                        session.syncTaskReminder(it)
                        _selectedTaskIds.value = _selectedTaskIds.value + it.updatedTask.id
                    }
                    _toastMessage.value = "已保存校园地点：$trimmed"
                    session.refreshRequests.trySend(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "保存选点时出错，请核对地点和提醒状态"
                } finally {
                    onFinished()
                }
            }
        }
    }

    fun deleteSavedPlace(place: PlaceEntity) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    val unboundIds = db.withTransaction {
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
                            repository.writeTaskRevision(task, unbound, unbound.changeSummary, "管理地点")
                        }
                        placeDao.delete(place)
                        boundTasks.map { it.id }.toSet()
                    }
                    if (_selectedDestinationId.value == place.id) _selectedDestinationId.value = null
                    _selectedTaskIds.value -= unboundIds
                    session.refreshRequests.trySend(Unit)
                    _toastMessage.value = "已删除「${place.name}」"
                    if (unboundIds.isNotEmpty()) session.reconcileTaskReminders()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "管理地点时出错，请核对地点和提醒状态"
                }
            }
        }
    }

    fun updateSavedPlaceCoordinates(place: PlaceEntity, latitude: Double, longitude: Double) {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        viewModelScope.launch {
            if (placeDao.updateCoordinates(place.id, latitude, longitude) == 0) {
                _toastMessage.value = "此地点已删除"
                return@launch
            }
            _toastMessage.value = "已校正「${place.name}」的坐标"
            session.refreshRequests.trySend(Unit)
        }
    }

}
