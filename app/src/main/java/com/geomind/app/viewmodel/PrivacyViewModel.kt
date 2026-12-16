package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.CloudRelayQuotaException
import com.geomind.app.service.IncompleteNotificationCard
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.NotificationSourceMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PrivacyToggleState(
    val masterListenEnabled: Boolean = true,
    val allowSmsDelivery: Boolean = true,
    val allowStudyApps: Boolean = true,
    val allowQqGroup: Boolean = true,
    val allowWeChatPrivate: Boolean = false
)

@dagger.hilt.android.lifecycle.HiltViewModel
internal class PrivacyViewModel @javax.inject.Inject constructor(private val session: ActivitySession) : AndroidViewModel(session.application) {
    private val db = session.db
    private val repository = session.repository
    private val locks = session.locks
    private val taskWrites = session.taskWrites
    private val ocrImports = session.ocrImports
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _selectedDestinationId = session._selectedDestinationId
    private val _pendingProposals = session._pendingProposals
    private val logDao = db.captureLogDao()
    val captureLogs: StateFlow<List<CaptureLogEntity>> = logDao.observeLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _privacyState = MutableStateFlow(PrivacyToggleState())
    val privacyState: StateFlow<PrivacyToggleState> = _privacyState.asStateFlow()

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
                withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _toastMessage.value = "无法清除已保存的代理配置"
            }
        }
    }

    fun updatePrivacy(transform: (PrivacyToggleState) -> PrivacyToggleState) {
        _privacyState.value = transform(_privacyState.value)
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

    val reminderTraces = db.reminderTraceDao().observe()

    fun clearReminderTraces() = com.geomind.app.service.AlarmJournal.clear(getApplication())

    fun clearAudit() {
        viewModelScope.launch { taskWrites.withLock { logDao.clearAll() } }
    }

    fun clearNotificationMetrics() {
        NotificationCaptureStore.clearMetrics()
        _toastMessage.value = "已清空通知捕获实测统计"
    }

    fun clearAllLocalData() {
        ocrImports.cancel()
        viewModelScope.launch {
            locks.exclusively {
                    repository.clearData { NotificationCaptureStore.clearLocalSettings(getApplication()) }
                    _pendingProposals.value = emptyList()
                    _selectedTaskIds.value = emptySet()
                    _selectedDestinationId.value = null
                    session.reconcileTaskReminders()
                    clearReminderTraces()
                    withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication()) }
                    _toastMessage.value = "已清空本机事项、地点、待核对提议、历史记录与诊断日志"
            }
        }
    }

}
