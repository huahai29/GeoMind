package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.lifecycle.HiltViewModel
internal class PlaceViewModel @javax.inject.Inject constructor(
    private val session: ActivitySession,
    private val repository: TaskRepository
) : AndroidViewModel(session.application) {
    private val taskWrites = session.taskWrites
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _routeDestination = session._routeDestination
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
                    val saved = repository.bindPlace(
                        targetTask, trimmed, latitude, longitude, closeHour,
                        isCommonDestination, operationId
                    ) { conflict = it }
                    if (!repository.hasReceipt(operationId)) {
                        conflict?.let(onConflict)
                        _toastMessage.value = if (conflict == null) "目标事项已删除或完成"
                            else "事项已更新，已保留选点，请核对后再次保存"
                        return@withLock
                    }
                    if (selectAsDestination && saved != null) {
                        _routeDestination.value = RouteDestination(saved.first)
                    }
                    onSaved()
                    saved?.second?.let {
                        session.syncTaskReminder(it)
                        if (_routeDestination.value?.taskId != it.updatedTask.id) {
                            _selectedTaskIds.value += it.updatedTask.id
                        }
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
                    val unboundIds = repository.deletePlace(place)
                    if (_routeDestination.value?.placeId == place.id) _routeDestination.value = null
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
            if (repository.correctPlace(place.id, latitude, longitude) == 0) {
                _toastMessage.value = "此地点已删除"
                return@launch
            }
            _toastMessage.value = "已校正「${place.name}」的坐标"
            session.refreshRequests.trySend(Unit)
        }
    }
}
