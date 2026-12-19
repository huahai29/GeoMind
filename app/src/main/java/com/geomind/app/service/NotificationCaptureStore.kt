package com.geomind.app.service

import com.geomind.app.diagnostics.*

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.cleanConversationTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
    val hiddenMessages: Boolean = false,
    val manualReview: Boolean = false,
    val truncated: Boolean = false,
    val conversationKey: String? = null
)

/**
 * 精细白名单配置持久化 + 通知服务与 UI 间的实时事件总线
 */
object NotificationCaptureStore {
    internal val guard = CaptureGuard()
    private val reconnect = NotificationListenerReconnect(this, ::refreshSystemAccess) { context ->
        pruneInbox(context, granted = false, requireStillRevoked = true)
    }
    internal val attempt = reconnect.attempt
    val connecting = reconnect.connecting
    val needsReconnect = reconnect.needsReconnect

    @Synchronized
    fun requestConnection(context: Context, manual: Boolean = false, foreground: Boolean = false) {
        ensureLoaded(context)
        reconnect.request(context.applicationContext, manual, foreground)
    }

    @Volatile
    internal var isClearing: Boolean = false
        private set

    @Synchronized
    internal fun setClearing(clearing: Boolean) {
        isClearing = clearing
        if (clearing) invalidateCaptures()
    }

    @Synchronized
    internal fun canContinueParsing(ticket: CaptureTicket, current: Boolean = true): Boolean =
        !isClearing && ticket.valid(generation, hasSystemAccess.value, config.value, current)


    private const val PREF_NAME = "geomind_notification_whitelist"
    private const val KEY_MASTER = "master_enabled"
    private const val KEY_QQ_KEYWORDS = "qq_group_keywords"
    private const val KEY_CUSTOM_APPS = "custom_monitored_apps_json"
    private const val KEY_APP_CONVERSATIONS = "app_conversations_json"
    private const val KEY_EXCLUDED_TITLES = "excluded_dialog_titles_json"
    private const val KEY_OBSERVED_TITLES = "observed_dialog_titles_json"
    private const val MAX_OBSERVED_TITLES_PER_APP = 30

    private val _config = MutableStateFlow(NotificationWhitelistConfig())
    val config: StateFlow<NotificationWhitelistConfig> = _config.asStateFlow()

    private data class BodyPreview(val packageName: String, val conversationKey: String?, val body: String, val epoch: Long)

    // The inbox stores masked evidence. The full notification is available while this process lives.
    private val previews = LinkedHashMap<String, BodyPreview>()

    @Synchronized
    internal fun rememberPreview(entries: List<NotificationInboxEntry>, body: String, expectedGeneration: Long) {
        if (generation != expectedGeneration) return
        entries.forEach { previews[it.id] = BodyPreview(it.packageName, it.conversationKey, body, expectedGeneration) }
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
    private val _observedDialogTitles = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val observedDialogTitles: StateFlow<Map<String, List<String>>> = _observedDialogTitles.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()
    private val _hasSystemAccess = MutableStateFlow(false)
    val hasSystemAccess = _hasSystemAccess.asStateFlow()

    @Synchronized
    fun refreshSystemAccess(context: Context): Boolean {
        val granted = runCatching {
            if (Build.VERSION.SDK_INT >= 27) {
                val component = ComponentName(context, GeoMindNotificationListener::class.java)
                context.getSystemService(NotificationManager::class.java)
                    ?.isNotificationListenerAccessGranted(component) == true
            } else {
                context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
            }
        }.getOrDefault(false)
        if (!granted && _hasSystemAccess.value) {
            invalidateCaptures()
            _incompleteCards.value = emptyList()
            _observedDialogTitles.value = emptyMap()
            discovery.clear()
            _verifiedCandidates.value = emptyMap()
            previews.clear()
        }
        if (!granted) {
            reconnect.revoke()
            activeTitleReader = null
            _isListenerConnected.value = false
            pendingHeadings.retain(emptySet())
        }
        _hasSystemAccess.value = granted
        return granted
    }

    internal suspend fun pruneInbox(
        context: Context, granted: Boolean, snapshot: NotificationWhitelistConfig = config.value,
        requireStillRevoked: Boolean = false
    ) {
        val db = GeoMindDatabase.getInstance(context)
        db.withTransaction {
            if (requireStillRevoked && refreshSystemAccess(context)) return@withTransaction
            val inbox = db.notificationInboxDao()
            if (!granted) {
                inbox.clear()
            } else {
                for (entry in inbox.pending()) {
                    if (!snapshot.allowsCapture(entry.packageName, entry.conversationKey)) {
                        inbox.consume(entry.id)
                    }
                }
            }
            val cutoff = System.currentTimeMillis() - NotificationInbox.RETENTION_MS
            inbox.prune(cutoff)
            db.captureLogDao().prune(cutoff)
        }
    }

    @Volatile private var activeTitleReader: ((Set<String>, Token?, (Step) -> Unit) -> List<FollowedConversation>)? = null
    @Volatile private var initialized = false
    private val captures = CaptureEpoch(this)
    val generation: Long get() = captures.current

    private val completions = ConversationCompletion()

    @Synchronized
    internal fun invalidateCaptures() {
        completions.clear()
        captures.invalidate()
    }

    private fun currentCapture(item: ParsedProposalItem): Boolean =
        previews[item.operationId]?.epoch == generation && hasSystemAccess.value && config.value.allowsProposal(item)

    @Synchronized
    internal fun rememberConfirmed(item: ParsedProposalItem, task: TaskEntity) {
        if (currentCapture(item)) completions.remember(item, task, System.currentTimeMillis())
    }

    @Synchronized
    internal fun resolveFragment(item: ParsedProposalItem, tasks: List<TaskEntity>): ParsedProposalItem {
        if (!currentCapture(item)) return item
        return completions.resolve(item, tasks, System.currentTimeMillis())
    }

    internal suspend fun processCapture(expected: Long, parse: suspend () -> Unit) =
        captures.runIfCurrent(expected, parse)

    @Volatile var metricsGeneration = 0L
        private set

    val currentDeviceLabel: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

    @Synchronized
    internal fun listenerConnected(context: Context, owner: Any, titleReader: (Set<String>, Token?, (Step) -> Unit) -> List<FollowedConversation>) {
        if (!refreshSystemAccess(context)) return
        if (reconnect.attach(owner)) invalidateCaptures()
        activeTitleReader = titleReader
        _isListenerConnected.value = true
    }

    @Synchronized
    internal fun ownsListenerConnection(owner: Any) = reconnect.owns(owner) && hasSystemAccess.value

    @Synchronized
    internal fun listenerDisconnected(context: Context, owner: Any) {
        if (!reconnect.detach(owner)) return
        activeTitleReader = null
        _isListenerConnected.value = false
        invalidateCaptures()
        reconnect.retry(context.applicationContext)
    }

    internal val discovery = DiscoveryTracker()
    private val _verifiedCandidates = MutableStateFlow<Map<String, List<FollowedConversation>>>(emptyMap())
    internal val verifiedCandidates = _verifiedCandidates.asStateFlow()

    @Synchronized
    internal fun recordVerifiedCandidate(appId: String, candidate: FollowedConversation) {
        val key = candidate.conversationKey ?: return
        val map = _verifiedCandidates.value
        val existing = map[appId].orEmpty().firstOrNull { it.conversationKey == key }
        if (existing != null && (candidate.name == UNNAMED_CONVERSATION || candidate.name.isBlank())) return
        val previous = map[appId].orEmpty().filterNot { it.conversationKey == key }
        _verifiedCandidates.value = map + (appId to (listOf(candidate.copy(
            name = cleanConversationTitle(candidate.name).ifBlank { UNNAMED_CONVERSATION })) + previous)
            .take(MAX_OBSERVED_TITLES_PER_APP))
    }

    /** Only cleaned non-empty labels, never notification bodies. */
    @Synchronized
    fun recordObservedDialogTitle(context: Context?, appId: String, rawTitle: String?) {
        context?.let(::ensureLoaded)
        val cleaned = cleanConversationTitle(rawTitle)
        if (cleaned.isEmpty()) return
        val currentMap = _observedDialogTitles.value
        val existing = currentMap[appId].orEmpty()
        if (existing.firstOrNull() == cleaned) return
        val updatedList = (listOf(cleaned) + existing.filterNot { it == cleaned }).take(MAX_OBSERVED_TITLES_PER_APP)
        // Discovery is ephemeral: only explicitly followed conversations belong on disk.
        _observedDialogTitles.value = currentMap + (appId to updatedList)
    }

    @Synchronized
    internal fun mergeActiveTitlesForApp(appId: String, packages: Set<String>, matchesSearch: ((String) -> Boolean)? = null): Set<Step> {
        val trace = flowTrace.begin(when (appId) { "qq" -> Entry.REFRESH_QQ; "wechat" -> Entry.REFRESH_WECHAT; else -> Entry.REFRESH })
        if (!hasSystemAccess.value) { flowTrace.mark(trace, Step.NO_ACCESS); return setOf(Step.NO_ACCESS) }
        if (!config.value.masterListenEnabled) { flowTrace.mark(trace, Step.MASTER_OFF); return setOf(Step.MASTER_OFF) }
        val reader = activeTitleReader ?: run { flowTrace.mark(trace, Step.DISCONNECTED); return setOf(Step.DISCONNECTED) }
        flowTrace.mark(trace, Step.CONNECTED)
        val reasons = mutableSetOf<Step>()
        reader(packages, trace) { reasons.add(it) }.asReversed()
            .forEach { candidate -> recordVerifiedCandidate(appId, candidate) }
        if (trace != null) {
            val followed = config.value.conversationsForApp(appId).mapNotNull { it.conversationKey }.toSet()
            val all = _verifiedCandidates.value[appId].orEmpty()
            flowTrace.mark(trace, Step.ALREADY_FOLLOWED, followed.size)
            val pending = all.filterNot { it.conversationKey in followed }
            val labels = pending.map { it.name } + pendingHeadings.titles.value.filterKeys { it.app == appId }.values
            flowTrace.mark(trace, Step.VISIBLE_BEFORE_SEARCH, labels.size)
            matchesSearch?.let { search -> flowTrace.mark(trace, Step.VISIBLE_AFTER_SEARCH, labels.count(search)) }
        }
        return reasons
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val master = prefs.getBoolean(KEY_MASTER, true)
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
            val selection = NotificationAppSelectionPreferences.read(prefs, customApps)
            val perAppConversations = parseAppConversations(prefs.getString(KEY_APP_CONVERSATIONS, null)).toMutableMap()
            followed.forEach { (chatApp, set) ->
                if (set.isNotEmpty() && chatApp.appId !in perAppConversations) {
                    perAppConversations[chatApp.appId] = set
                }
            }
            if (prefs.contains(KEY_OBSERVED_TITLES)) prefs.edit().remove(KEY_OBSERVED_TITLES).apply()
            _config.value = NotificationWhitelistConfig(
                masterListenEnabled = master,
                enabledAppIds = selection.enabledAppIds,
                pausedGroupSelections = selection.pausedGroupSelections,
                followedConversations = followed,
                appConversations = perAppConversations,
                customApps = customApps,
                excludedTitles = parseAppConversations(prefs.getString(KEY_EXCLUDED_TITLES, null))
                    .mapValues { (_, rules) -> rules.map { it.name }.toSet() },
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
        invalidateCaptures()
        discovery.retain(updated.enabledAppIds.takeIf { updated.masterListenEnabled }.orEmpty())
        val prior = _config.value
        _config.value = updated
        val enabled = updated.enabledAppIds.filterTo(mutableSetOf()) { updated.masterListenEnabled }
        pendingHeadings.retain(enabled)
        _verifiedCandidates.value = _verifiedCandidates.value.filterKeys { it in enabled }
        if (!updated.masterListenEnabled) reconnect.resetRetries()
        else if (!prior.masterListenEnabled || prior.enabledAppIds != updated.enabledAppIds) {
            reconnect.onEnabled(context.applicationContext)
            updated.allApps().filter { it.id in enabled && it.id in setOf("qq", "wechat") }
                .forEach { mergeActiveTitlesForApp(it.id, it.packages) }
        }
        previews.entries.removeAll { (_, preview) -> !updated.allowsCapture(preview.packageName, preview.conversationKey) }
        _incompleteCards.update { cards ->
            cards.filter { updated.allowsCapture(it.packageName, it.conversationKey) }
        }
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_MASTER, updated.masterListenEnabled)
            .also { NotificationAppSelectionPreferences.write(it, updated) }
            .putString(KEY_CUSTOM_APPS, serializeCustomApps(updated.customApps))
            .putString(KEY_APP_CONVERSATIONS, serializeAppConversations(updated.appConversations))
            .putString(KEY_EXCLUDED_TITLES, serializeAppConversations(updated.excludedTitles.mapValues { (_, names) ->
                names.map { FollowedConversation(it, ConversationMatch.EXACT) }.toSet()
            }))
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
        if (isClearing || generation != expectedGeneration) return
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
        updateConfig(context) {
            NotificationWhitelistConfig(
                masterListenEnabled = false, enabledAppIds = emptySet(),
                pausedGroupSelections = AppGroup.entries.associateWith { emptySet() }
            )
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().remove(KEY_OBSERVED_TITLES).apply()
        clearMetricsAndPending()
    }

    @Synchronized
    fun clearMetricsAndPending() {
        invalidateCaptures()
        clearMetrics()
        _incompleteCards.value = emptyList()
        _observedDialogTitles.value = emptyMap()
        discovery.clear()
        pendingHeadings.retain(emptySet())
        _verifiedCandidates.value = emptyMap()
        previews.clear()
    }
}
