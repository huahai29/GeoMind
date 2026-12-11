package com.geomind.app.service

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.provider.Telephony
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.ParsedProposalItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 残缺/被截断通知引导卡片（保留系统原通知 contentIntent，支持一键打开原群并截屏补全）
 */
data class IncompleteNotificationCard(
    val id: Long,
    val sourceLabel: String,
    val packageName: String,
    val snippet: String,
    val contentIntent: PendingIntent?,
    val receivedAtMillis: Long
)

/**
 * 按「机型 × 来源」记录的通知捕获实测统计（直接支撑 Phase 4 分子/分母报表）
 */
data class NotificationSourceMetrics(
    val deviceModel: String,
    val sourceName: String,
    val receivedCount: Int = 0,
    val completeBodyCount: Int = 0,
    val emptyShellCount: Int = 0,
    val truncatedCount: Int = 0,
    val totalLatencyMs: Long = 0L
) {
    val avgLatencyMs: Long
        get() = if (completeBodyCount > 0) totalLatencyMs / completeBodyCount else 0L
}

/**
 * 精细白名单配置持久化 + 通知服务与 UI 间的实时事件总线
 */
object NotificationCaptureStore {

    private const val PREF_NAME = "geomind_notification_whitelist"
    private const val KEY_MASTER = "master_enabled"
    private const val KEY_GROUPS = "enabled_groups"
    private const val KEY_APPS = "enabled_apps"
    private const val KEY_QQ_KEYWORDS = "qq_group_keywords"

    private val _config = MutableStateFlow(NotificationWhitelistConfig())
    val config: StateFlow<NotificationWhitelistConfig> = _config.asStateFlow()

    private val _incompleteCards = MutableStateFlow<List<IncompleteNotificationCard>>(emptyList())
    val incompleteCards: StateFlow<List<IncompleteNotificationCard>> = _incompleteCards.asStateFlow()

    private val _incomingProposals = MutableStateFlow<List<ParsedProposalItem>>(emptyList())
    val incomingProposals: StateFlow<List<ParsedProposalItem>> = _incomingProposals.asStateFlow()

    private val _sourceMetrics = MutableStateFlow<List<NotificationSourceMetrics>>(emptyList())
    val sourceMetrics: StateFlow<List<NotificationSourceMetrics>> = _sourceMetrics.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    private var initialized = false

    val currentDeviceLabel: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

    fun setListenerConnected(connected: Boolean) {
        _isListenerConnected.value = connected
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val master = prefs.getBoolean(KEY_MASTER, true)
            val groupNames = prefs.getStringSet(KEY_GROUPS, null)
            val groups = if (groupNames == null) {
                MonitoredAppCatalog.defaultEnabledGroups()
            } else {
                groupNames.mapNotNull { runCatching { AppGroup.valueOf(it) }.getOrNull() }.toSet()
            }
            val apps = prefs.getStringSet(KEY_APPS, null) ?: MonitoredAppCatalog.defaultEnabledAppIds()
            val qqKeywords = prefs.getString(KEY_QQ_KEYWORDS, "通知,班,实验,课程,体测") ?: ""
            val defaultSmsPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(appContext) }.getOrNull()
            _config.value = NotificationWhitelistConfig(
                masterListenEnabled = master,
                enabledGroups = groups,
                enabledAppIds = apps.toSet(),
                qqGroupKeywordsRaw = qqKeywords,
                dynamicDefaultSmsPackage = defaultSmsPkg
            )
            initialized = true
        }
    }

    fun updateConfig(context: Context, transform: (NotificationWhitelistConfig) -> NotificationWhitelistConfig) {
        ensureLoaded(context)
        val updated = transform(_config.value)
        _config.value = updated
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_MASTER, updated.masterListenEnabled)
            .putStringSet(KEY_GROUPS, updated.enabledGroups.map { it.name }.toSet())
            .putStringSet(KEY_APPS, updated.enabledAppIds)
            .putString(KEY_QQ_KEYWORDS, updated.qqGroupKeywordsRaw)
            .apply()
    }

    fun pushIncomingProposals(proposals: List<ParsedProposalItem>) {
        if (proposals.isEmpty()) return
        _incomingProposals.value = _incomingProposals.value + proposals
    }

    fun consumeIncomingProposals(): List<ParsedProposalItem> {
        val current = _incomingProposals.value
        if (current.isNotEmpty()) {
            _incomingProposals.value = emptyList()
        }
        return current
    }

    fun addIncompleteCard(card: IncompleteNotificationCard) {
        _incompleteCards.value = (listOf(card) + _incompleteCards.value).take(5)
    }

    fun dismissIncompleteCard(id: Long) {
        _incompleteCards.value = _incompleteCards.value.filterNot { it.id == id }
    }

    fun recordMetric(
        sourceName: String,
        isCompleteBody: Boolean = false,
        isEmptyShell: Boolean = false,
        isTruncated: Boolean = false,
        latencyMs: Long = 0L
    ) {
        val device = currentDeviceLabel
        val current = _sourceMetrics.value.toMutableList()
        val idx = current.indexOfFirst { it.deviceModel == device && it.sourceName == sourceName }
        if (idx >= 0) {
            val old = current[idx]
            current[idx] = old.copy(
                receivedCount = old.receivedCount + 1,
                completeBodyCount = old.completeBodyCount + if (isCompleteBody) 1 else 0,
                emptyShellCount = old.emptyShellCount + if (isEmptyShell) 1 else 0,
                truncatedCount = old.truncatedCount + if (isTruncated) 1 else 0,
                totalLatencyMs = old.totalLatencyMs + if (isCompleteBody) latencyMs else 0L
            )
        } else {
            current.add(
                NotificationSourceMetrics(
                    deviceModel = device,
                    sourceName = sourceName,
                    receivedCount = 1,
                    completeBodyCount = if (isCompleteBody) 1 else 0,
                    emptyShellCount = if (isEmptyShell) 1 else 0,
                    truncatedCount = if (isTruncated) 1 else 0,
                    totalLatencyMs = if (isCompleteBody) latencyMs else 0L
                )
            )
        }
        _sourceMetrics.value = current
    }

    fun clearMetricsAndPending() {
        _sourceMetrics.value = emptyList()
        _incompleteCards.value = emptyList()
        _incomingProposals.value = emptyList()
    }
}
