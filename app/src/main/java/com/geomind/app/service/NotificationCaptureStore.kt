package com.geomind.app.service

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.migrateEnabledNotificationApps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 残缺/被截断通知引导卡片（保留系统原通知 contentIntent，支持一键打开原群并截屏补全）
 */
data class IncompleteNotificationCard(
    val id: Long,
    val sourceLabel: String,
    val packageName: String,
    val snippet: String,
    val contentIntent: PendingIntent?,
    val receivedAtMillis: Long,
    val notificationTitle: String = "",
    val hiddenMessages: Boolean = false,
    val manualReview: Boolean = false,
    val truncated: Boolean = false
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
    val queueFullCount: Int = 0,
    val totalLatencyMs: Long = 0L
) {
    val avgLatencyMs: Long
        get() = (completeBodyCount - queueFullCount).let { parsed -> if (parsed > 0) totalLatencyMs / parsed else 0L }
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

    private data class BodyPreview(val packageName: String, val title: String, val body: String)

    // The inbox stores masked evidence. The full notification is available while this process lives.
    private val previews = LinkedHashMap<String, BodyPreview>()

    @Synchronized
    internal fun rememberPreview(entries: List<NotificationInboxEntry>, body: String, expectedGeneration: Long) {
        if (generation != expectedGeneration) return
        entries.forEach { previews[it.id] = BodyPreview(it.packageName, it.notificationTitle, body) }
        while (previews.size > 200) previews.remove(previews.keys.first())
    }

    @Synchronized
    internal fun previewBody(id: String): String? = previews[id]?.body

    private val _incompleteCards = MutableStateFlow<List<IncompleteNotificationCard>>(emptyList())
    val incompleteCards: StateFlow<List<IncompleteNotificationCard>> = _incompleteCards.asStateFlow()


    private val _sourceMetrics = MutableStateFlow<List<NotificationSourceMetrics>>(emptyList())
    val sourceMetrics: StateFlow<List<NotificationSourceMetrics>> = _sourceMetrics.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()
    private val _hasSystemAccess = MutableStateFlow(false)
    val hasSystemAccess = _hasSystemAccess.asStateFlow()

    @Synchronized
    fun refreshSystemAccess(context: Context): Boolean {
        val granted = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        if (!granted && _hasSystemAccess.value) {
            _generation.value++
            _incompleteCards.value = emptyList()
            previews.clear()
        }
        _hasSystemAccess.value = granted
        return granted
    }

    internal suspend fun pruneInbox(
        context: Context, granted: Boolean, snapshot: NotificationWhitelistConfig = config.value
    ) {
        val db = GeoMindDatabase.getInstance(context)
        db.withTransaction {
            val inbox = db.notificationInboxDao()
            if (!granted) {
                inbox.clear()
            } else {
                for (entry in inbox.pending()) {
                    if (!snapshot.allowsNotification(entry.packageName, entry.notificationTitle)) {
                        inbox.consume(entry.id)
                    }
                }
            }
            val cutoff = System.currentTimeMillis() - NotificationInbox.RETENTION_MS
            inbox.prune(cutoff)
            db.captureLogDao().prune(cutoff)
        }
    }

    @Volatile private var activeTitleReader: ((FollowedChatApp) -> List<String>)? = null
    @Volatile private var initialized = false
    private val _generation = MutableStateFlow(0L)
    val generationChanges = _generation.asStateFlow()
    val generation: Long get() = _generation.value
    @Volatile var metricsGeneration = 0L
        private set

    val currentDeviceLabel: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

    @Synchronized
    fun setListenerConnected(
        connected: Boolean,
        titleReader: ((FollowedChatApp) -> List<String>)? = null
    ) {
        activeTitleReader = if (connected) titleReader else null
        if (!connected && _isListenerConnected.value) _generation.value++
        _isListenerConnected.value = connected
    }

    fun currentConversationTitles(app: FollowedChatApp): List<String> {
        if (app.appId !in config.value.enabledAppIds) return emptyList()
        return activeTitleReader?.invoke(app).orEmpty()
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val master = prefs.getBoolean(KEY_MASTER, true)
            val groupNames = prefs.getStringSet(KEY_GROUPS, null)
            val apps = prefs.getStringSet(KEY_APPS, null) ?: MonitoredAppCatalog.defaultEnabledAppIds()
            val legacyQq = prefs.getString(KEY_QQ_KEYWORDS, null)
                ?.takeUnless { it == "通知,班,实验,课程,体测" }
                .orEmpty()
                .split(",", "，", " ", "\n")
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toSet()
            val followed = FollowedChatApp.entries.associateWith { app ->
                ConversationMatch.entries.flatMap { match ->
                    val legacy = if (app == FollowedChatApp.QQ && match == ConversationMatch.KEYWORD) legacyQq else emptySet()
                    (prefs.getStringSet("followed_${app.appId}_${match.name}", null) ?: legacy)
                        .map { FollowedConversation(it, match) }
                }.toSet()
            }
            val defaultSmsPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(appContext) }.getOrNull()
            _config.value = NotificationWhitelistConfig(
                masterListenEnabled = master,
                enabledAppIds = migrateEnabledNotificationApps(apps, groupNames),
                followedConversations = followed,
                dynamicDefaultSmsPackage = defaultSmsPkg
            )
            initialized = true
        }
    }

    @Synchronized
    fun updateConfig(context: Context, transform: (NotificationWhitelistConfig) -> NotificationWhitelistConfig) {
        ensureLoaded(context)
        val updated = transform(_config.value)
        if (updated == _config.value) return
        _generation.value++
        _config.value = updated
        previews.entries.removeAll { (_, preview) -> !updated.allowsNotification(preview.packageName, preview.title) }
        _incompleteCards.update { cards ->
            cards.filter { updated.allowsNotification(it.packageName, it.notificationTitle) }
        }
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_MASTER, updated.masterListenEnabled)
            .putStringSet(KEY_APPS, updated.enabledAppIds)
            .remove(KEY_GROUPS)
            .remove(KEY_QQ_KEYWORDS)
            .also { editor ->
                FollowedChatApp.entries.forEach { app ->
                    val entries = updated.conversationsFor(app)
                    ConversationMatch.entries.forEach { match ->
                        val names = entries.filter { it.match == match }.map { it.name }.toSet()
                        editor.putStringSet("followed_${app.appId}_${match.name}", names)
                    }
                }
            }
            .apply()
    }

    @Synchronized
    fun addIncompleteCard(card: IncompleteNotificationCard, expectedGeneration: Long) {
        if (generation != expectedGeneration) return
        _incompleteCards.update { (listOf(card) + it).take(5) }
    }

    fun dismissIncompleteCard(id: Long) {
        _incompleteCards.update { cards -> cards.filterNot { it.id == id } }
    }

    @Synchronized
    fun recordMetric(
        expectedGeneration: Long,
        expectedMetricsGeneration: Long,
        sourceName: String,
        isCompleteBody: Boolean = false,
        isEmptyShell: Boolean = false,
        isTruncated: Boolean = false,
        latencyMs: Long = 0L,
        queueFull: Boolean = false
    ) {
        if (generation != expectedGeneration || metricsGeneration != expectedMetricsGeneration) return
        val device = currentDeviceLabel
        _sourceMetrics.update { metrics ->
            val idx = metrics.indexOfFirst { it.deviceModel == device && it.sourceName == sourceName }
            val old = metrics.getOrNull(idx) ?: NotificationSourceMetrics(device, sourceName)
            val updated = old.copy(
                receivedCount = old.receivedCount + 1,
                completeBodyCount = old.completeBodyCount + if (isCompleteBody) 1 else 0,
                emptyShellCount = old.emptyShellCount + if (isEmptyShell) 1 else 0,
                truncatedCount = old.truncatedCount + if (isTruncated) 1 else 0,
                queueFullCount = old.queueFullCount + if (queueFull) 1 else 0,
                totalLatencyMs = old.totalLatencyMs + if (isCompleteBody) latencyMs else 0L
            )
            if (idx < 0) metrics + updated else metrics.toMutableList().apply { this[idx] = updated }
        }
    }

    @Synchronized
    fun clearMetrics() {
        metricsGeneration++
        _sourceMetrics.value = emptyList()
    }

    @Synchronized
    fun clearMetricsAndPending() {
        _generation.value++
        clearMetrics()
        _incompleteCards.value = emptyList()
        previews.clear()
    }
}
