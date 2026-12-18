package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.CloudRelayQuotaException
import com.geomind.app.service.IncompleteNotificationCard
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.NotificationSourceMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@dagger.hilt.android.lifecycle.HiltViewModel
internal class PrivacyViewModel @javax.inject.Inject constructor(
    private val session: ActivitySession,
    private val repository: TaskRepository
) : AndroidViewModel(session.application) {
    val diagnostics = DiagnosticActions(viewModelScope)
    val flowDiagnostics = TraceActions(session.application, viewModelScope)
    private val locks = session.locks
    private val taskWrites = session.taskWrites
    private val ocrImports = session.ocrImports
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _routeDestination = session._routeDestination
    private val _pendingProposals = session._pendingProposals
    val captureLogs: StateFlow<List<CaptureLogEntity>> = repository.observeLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Phase 3B：持久化精细化 App 白名单、残缺通知引导卡、按机型×来源捕获统计
    val whitelistConfig: StateFlow<NotificationWhitelistConfig> = NotificationCaptureStore.config
    val incompleteNotifications: StateFlow<List<IncompleteNotificationCard>> = NotificationCaptureStore.incompleteCards
    val notificationMetrics: StateFlow<List<NotificationSourceMetrics>> = NotificationCaptureStore.sourceMetrics
    val notificationRelay = NotificationCloudSettings.endpoint

    fun enableNotificationRelay(onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    NotificationCloudSettings.enableManaged(getApplication())
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CloudRelayQuotaException) {
                    "云解析额度暂不可用，请稍后重试"
                } catch (_: Exception) {
                    "暂时无法开启云解析，请检查网络后重试"
                }
            }
            onResult(error)
        }
    }

    fun configureNotificationRelay(address: String, token: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    NotificationCloudSettings.configure(getApplication(), address, token)
                    null
                } catch (e: IllegalArgumentException) {
                    e.message ?: "请核对代理地址和访问令牌"
                } catch (_: Exception) {
                    "无法保存代理配置"
                }
            }
            onResult(error)
        }
    }

    fun disableNotificationRelay() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication(), retainCustom = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _toastMessage.value = "本次已关闭云解析，但无法保存关闭状态，请重试"
            }
        }
    }

    fun updateWhitelistConfig(transform: (NotificationWhitelistConfig) -> NotificationWhitelistConfig) {
        NotificationCaptureStore.updateConfig(getApplication(), transform)
        val updated = NotificationCaptureStore.config.value
        _pendingProposals.value = _pendingProposals.value.filter(updated::allowsProposal)
        viewModelScope.launch {
            taskWrites.withLock {
                NotificationCaptureStore.pruneInbox(getApplication(), NotificationCaptureStore.hasSystemAccess.value, updated)
            }
        }
    }

    fun dismissIncompleteNotification(id: Long) {
        NotificationCaptureStore.dismissIncompleteCard(id)
    }

    val reminderTraces = repository.observeTraces()

    fun clearReminderTraces() = com.geomind.app.service.AlarmJournal.clear(getApplication())

    fun clearAudit() {
        viewModelScope.launch { taskWrites.withLock { repository.clearLogs() } }
    }

    fun clearNotificationMetrics() {
        NotificationCaptureStore.clearMetrics()
        _toastMessage.value = "已清空通知捕获实测统计"
    }

    fun clearAllLocalData() {
        if (session.clearingLocalData) return
        session.clearingLocalData = true
        com.geomind.app.diagnostics.flowTrace.clear()
        NotificationCaptureStore.setClearing(true)
        NotificationCloudSettings.importGate.invalidate()
        ocrImports.cancel()
        viewModelScope.launch {
            try {
                locks.exclusively {
                    repository.clearData { NotificationCaptureStore.clearLocalSettings(getApplication()) }
                    com.geomind.app.service.LocalAssistSettings.prefs(getApplication()).edit().clear().apply()
                    _pendingProposals.value = emptyList()
                    _selectedTaskIds.value = emptySet()
                    _routeDestination.value = null
                    session.reconcileTaskReminders()
                    clearReminderTraces()
                    withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication()) }
                    try {
                        com.geomind.app.performance.Diagnostics.clear()
                    } catch (e: java.lang.RuntimeException) {
                        if (e is CancellationException) throw e
                        _toastMessage.value = "事项已清空，性能记录清理失败，请在性能诊断中心重试"
                        return@exclusively
                    }
                    _toastMessage.value = "已清空本机事项、地点、待核对提议、历史记录与诊断日志"
                }
            } finally {
                NotificationCaptureStore.setClearing(false)
                session.clearingLocalData = false
            }
        }
    }
}
