package com.geomind.app.service

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.engine.migrateEnabledNotificationApps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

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
    val conversationKey: String? = null,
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
    internal val guard = CaptureGuard()
    private val rebindThrottle = RebindThrottle()
    private val disconnected = MutableStateFlow(false)
    val needsReconnect = disconnected.asStateFlow()

    private var connectionOwner: Any? = null
    private var attempt = 0L

    @Synchronized
    fun ownsConnection(owner: Any) = connectionOwner === owner

    @Synchronized
    fun requestConnection(context: Context, manual: Boolean = false) {
        val granted = refreshSystemAccess(context)
        if (!granted || isListenerConnected.value) disconnected.value = false
        if (!rebindThrottle.request(android.os.SystemClock.elapsedRealtime(), granted, isListenerConnected.value, manual)) return
        disconnected.value = false
        val request = ++attempt
        val component = android.content.ComponentName(context, GeoMindNotificationListener::class.java)
        runCatching { android.service.notification.NotificationListenerService.requestRebind(component) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            synchronized(this) {
                if (request == attempt) disconnected.value = hasSystemAccess.value && !isListenerConnected.value
            }
        }, 6_000)
    }

    @Synchronized
    internal fun canContinueParsing(ticket: CaptureTicket, current: Boolean = true): Boolean =
        ticket.valid(generation, hasSystemAccess.value, config.value, current)


    private const val PREF_NAME = "geomind_notification_whitelist"
    private const val KEY_MASTER = "master_enabled"
    private const val KEY_GROUPS = "enabled_groups"
    private const val KEY_APPS = "enabled_apps"
    private const val KEY_QQ_KEYWORDS = "qq_group_keywords"
    private const val KEY_CUSTOM_APPS = "custom_monitored_apps_json"
    private const val KEY_APP_CONVERSATIONS = "app_conversations_json"
    private const val KEY_OBSERVED_TITLES = "observed_dialog_titles_json"
    private const val MAX_OBSERVED_TITLES_PER_APP = 30

    private val _config = MutableStateFlow(NotificationWhitelistConfig())
    val config: StateFlow<NotificationWhitelistConfig> = _config.asStateFlow()

    private data class BodyPreview(val packageName: String, val title: String, val body: String, val conversationKey: String?)

    // The inbox stores masked evidence. The full notification is available while this process lives.
    private val previews = LinkedHashMap<String, BodyPreview>()

    @Synchronized
    internal fun rememberPreview(entries: List<NotificationInboxEntry>, body: String, expectedGeneration: Long) {
        if (generation != expectedGeneration) return
        entries.forEach { previews[it.id] = BodyPreview(it.packageName, it.notificationTitle, body, it.conversationKey) }
        while (previews.size > 200) previews.remove(previews.keys.first())
    }

    @Synchronized
    internal fun previewBody(id: String): String? = previews[id]?.body

    private val _incompleteCards = MutableStateFlow<List<IncompleteNotificationCard>>(emptyList())
    val incompleteCards: StateFlow<List<IncompleteNotificationCard>> = _incompleteCards.asStateFlow()


    private val _sourceMetrics = MutableStateFlow<List<NotificationSourceMetrics>>(emptyList())
    val sourceMetrics: StateFlow<List<NotificationSourceMetrics>> = _sourceMetrics.asStateFlow()

    /**
     * 本地仅记录每个 App 最近出现过的清洗后对话框标题（不存正文），供「待加入监听的对话框」列表展示
     */
    private val verified = MutableStateFlow<Map<String, List<FollowedConversation>>>(emptyMap())
    val verifiedCandidates = verified.asStateFlow()

    @Synchronized
    fun observeConversation(context: Context, appId: String, rawTitle: String?, key: String?) {
        val title = cleanConversationTitle(rawTitle)
        if (title.isEmpty()) return
        if (key == null) {
            recordObservedDialogTitle(context, appId, title)
            return
        }
        val entry = FollowedConversation(title, ConversationMatch.EXACT, key)
        val previous = verified.value[appId].orEmpty()
        verified.value = verified.value + (appId to (listOf(entry) + previous.filterNot {
            it.conversationKey == key
        }).take(MAX_OBSERVED_TITLES_PER_APP))
    }

    private val _observedDialogTitles = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val observedDialogTitles: StateFlow<Map<String, List<String>>> = _observedDialogTitles.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()
    private val _hasSystemAccess = MutableStateFlow(false)
    val hasSystemAccess = _hasSystemAccess.asStateFlow()

    @Synchronized
    fun refreshSystemAccess(context: Context): Boolean {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val component = android.content.ComponentName(context, GeoMindNotificationListener::class.java)
            runCatching { manager.isNotificationListenerAccessGranted(component) }
                .getOrElse { context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context) }
        } else {
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }
        if (!granted && _hasSystemAccess.value) {
            _generation.value++
            _incompleteCards.value = emptyList()
            verified.value = emptyMap()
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
                    if (!snapshot.allowsNotification(entry.packageName, entry.notificationTitle, entry.conversationKey)) {
                        inbox.consume(entry.id)
                    }
                }
            }
            val cutoff = System.currentTimeMillis() - NotificationInbox.RETENTION_MS
            inbox.prune(cutoff)
            db.captureLogDao().prune(cutoff)
        }
    }

    @Volatile private var activeTitleReader: ((Set<String>) -> List<String>)? = null
    @Volatile private var initialized = false
    private val _generation = MutableStateFlow(0L)
    val generationChanges = _generation.asStateFlow()
    val generation: Long get() = _generation.value
    @Volatile var metricsGeneration = 0L
        private set

    val currentDeviceLabel: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

    @Synchronized
    fun listenerConnected(owner: Any, titleReader: (Set<String>) -> List<String>) {
        if (connectionOwner != null && connectionOwner !== owner) _generation.value++
        connectionOwner = owner
        activeTitleReader = titleReader
        _isListenerConnected.value = true
        attempt++
        disconnected.value = false
    }

    @Synchronized
    fun listenerDisconnected(context: Context, owner: Any) {
        if (connectionOwner !== owner) return
        connectionOwner = null
        activeTitleReader = null
        _generation.value++
        _isListenerConnected.value = false
        val app = context.applicationContext
        if (!refreshSystemAccess(app)) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching { if (!hasSystemAccess.value) pruneInbox(app, false) }
                    .onFailure { android.util.Log.w("GeoMindNotification", "Inbox cleanup failed: " + it.javaClass.simpleName) }
            }
            return
        }
        // 重连不依赖已经销毁的 Service 作用域，旧实例也不能断开新连接。
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val epoch = ++attempt
        for (delay in listOf(1_000L, 5_000L, 17_000L)) {
            handler.postDelayed({
                synchronized(this) {
                    if (epoch != attempt || connectionOwner != null || !refreshSystemAccess(app)) return@postDelayed
                    val component = android.content.ComponentName(app, GeoMindNotificationListener::class.java)
                    runCatching { android.service.notification.NotificationListenerService.requestRebind(component) }
                    if (delay == 17_000L) disconnected.value = true
                }
            }, delay)
        }
    }

    fun currentConversationTitles(app: FollowedChatApp): List<String> =
        currentConversationTitlesForPackages(app.packages)

    fun currentConversationTitlesForPackages(packages: Set<String>): List<String> {
        if (packages.isEmpty()) return emptyList()
        return activeTitleReader?.invoke(packages).orEmpty()
    }

    /**
     * 仅记录清洗后的非空对话框标题（绝不存储正文），供 Tab 3「待加入监听的对话框」一键点选
     */
    @Synchronized
    fun recordObservedDialogTitle(context: Context?, appId: String, rawTitle: String?) {
        val cleaned = cleanConversationTitle(rawTitle)
        if (cleaned.isEmpty()) return
        val currentMap = _observedDialogTitles.value
        val existing = currentMap[appId].orEmpty()
        if (existing.firstOrNull() == cleaned) return
        val updatedList = (listOf(cleaned) + existing.filterNot { it == cleaned }).take(MAX_OBSERVED_TITLES_PER_APP)
        val nextMap = currentMap + (appId to updatedList)
        _observedDialogTitles.value = nextMap
        context?.applicationContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_OBSERVED_TITLES, serializeObservedTitles(nextMap))
            ?.apply()
    }

    @Synchronized
    fun mergeActiveTitlesForApp(context: Context, appId: String, packages: Set<String>) {
        if (!hasSystemAccess.value || !isListenerConnected.value || !config.value.masterListenEnabled ||
            appId !in config.value.enabledAppIds) return
        val activeTitles = currentConversationTitlesForPackages(packages)
        activeTitles.forEach { raw -> recordObservedDialogTitle(context, appId, raw) }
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
            val customApps = parseCustomApps(prefs.getString(KEY_CUSTOM_APPS, null))
            val perAppConversations = parseAppConversations(prefs.getString(KEY_APP_CONVERSATIONS, null)).toMutableMap()
            followed.forEach { (chatApp, set) ->
                if (set.isNotEmpty() && chatApp.appId !in perAppConversations) {
                    perAppConversations[chatApp.appId] = set
                }
            }
            _observedDialogTitles.value = parseObservedTitles(prefs.getString(KEY_OBSERVED_TITLES, null))
            _config.value = NotificationWhitelistConfig(
                masterListenEnabled = master,
                enabledAppIds = migrateEnabledNotificationApps(apps, groupNames) +
                    apps.filter { it.startsWith("custom:") },
                followedConversations = followed.mapValues { (app, entries) ->
                    perAppConversations[app.appId] ?: entries
                },
                appConversations = perAppConversations,
                customApps = customApps,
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
        previews.entries.removeAll { (_, preview) -> !updated.allowsNotification(preview.packageName, preview.title, preview.conversationKey) }
        _incompleteCards.update { cards ->
            cards.filter { updated.allowsNotification(it.packageName, it.notificationTitle, it.conversationKey) }
        }
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_MASTER, updated.masterListenEnabled)
            .putStringSet(KEY_APPS, updated.enabledAppIds)
            .putString(KEY_CUSTOM_APPS, serializeCustomApps(updated.customApps))
            .putString(KEY_APP_CONVERSATIONS, serializeAppConversations(updated.appConversations))
            .remove(KEY_GROUPS)
            .remove(KEY_QQ_KEYWORDS)
            .also { editor ->
                FollowedChatApp.entries.forEach { app ->
                    val entries = updated.conversationsFor(app)
                    ConversationMatch.entries.forEach { match ->
                        val names = entries.filter { it.match == match && it.conversationKey == null }.map { it.name }.toSet()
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
        guard.clear()
        metricsGeneration++
        _sourceMetrics.value = emptyList()
    }

    @Synchronized
    fun clearLocalSettings(context: Context) {
        updateConfig(context) { NotificationWhitelistConfig(masterListenEnabled = false, enabledAppIds = emptySet()) }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().remove(KEY_OBSERVED_TITLES).apply()
        clearMetricsAndPending()
    }

    @Synchronized
    fun clearMetricsAndPending() {
        _generation.value++
        clearMetrics()
        _incompleteCards.value = emptyList()
        verified.value = emptyMap()
        _observedDialogTitles.value = emptyMap()
        previews.clear()
    }

    private fun serializeCustomApps(apps: List<CustomMonitoredApp>): String {
        val arr = JSONArray()
        apps.forEach { app ->
            arr.put(
                JSONObject().apply {
                    put("pkg", app.packageName)
                    put("name", app.displayName)
                    put("group", app.group.name)
                }
            )
        }
        return arr.toString()
    }

    private fun parseCustomApps(raw: String?): List<CustomMonitoredApp> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pkg = obj.optString("pkg").trim()
                    val name = obj.optString("name").trim()
                    val group = runCatching { AppGroup.valueOf(obj.optString("group")) }.getOrNull()
                    if (pkg.isNotEmpty() && name.isNotEmpty() && group != null) {
                        add(CustomMonitoredApp(pkg, name, group))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeAppConversations(map: Map<String, Set<FollowedConversation>>): String {
        val root = JSONObject()
        map.forEach { (appId, entries) ->
            val arr = JSONArray()
            entries.forEach { entry ->
                arr.put(
                    JSONObject().apply {
                        put("name", entry.name)
                        put("match", entry.match.name)
                        entry.conversationKey?.let { put("conversationKey", it) }
                    }
                )
            }
            root.put(appId, arr)
        }
        return root.toString()
    }

    private fun parseAppConversations(raw: String?): Map<String, Set<FollowedConversation>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val appId = keys.next()
                    val arr = root.optJSONArray(appId) ?: continue
                    val set = LinkedHashSet<FollowedConversation>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val name = obj.optString("name").trim()
                        val match = runCatching { ConversationMatch.valueOf(obj.optString("match")) }
                            .getOrDefault(ConversationMatch.EXACT)
                        val key = obj.optString("conversationKey").takeIf { it.isNotBlank() }
                        if (name.isNotEmpty()) set.add(FollowedConversation(name, match, key))
                    }
                    put(appId, set)
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun serializeObservedTitles(map: Map<String, List<String>>): String {
        val root = JSONObject()
        map.forEach { (appId, titles) ->
            root.put(appId, JSONArray(titles))
        }
        return root.toString()
    }

    private fun parseObservedTitles(raw: String?): Map<String, List<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val appId = keys.next()
                    val arr = root.optJSONArray(appId) ?: continue
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val title = arr.optString(i).trim()
                            if (title.isNotEmpty()) add(title)
                        }
                    }
                    if (list.isNotEmpty()) put(appId, list)
                }
            }
        }.getOrDefault(emptyMap())
    }
}
