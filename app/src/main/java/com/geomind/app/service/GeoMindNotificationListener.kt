package com.geomind.app.service

import com.geomind.app.diagnostics.*
import android.app.Notification
import android.app.PendingIntent
import android.os.UserManager
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedConversation
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.engine.ExtractionOutcome
import com.geomind.app.engine.FourFieldNotificationInput
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.NotificationFourFieldExtractor
import com.geomind.app.engine.NotificationExtractionResult
import com.geomind.app.engine.referenceTime
import com.geomind.app.engine.trustedSendTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import com.geomind.app.engine.NotificationReplayFilter
import com.geomind.app.engine.ParsedProposalItem

/**
 * Phase 3B Android 官方通知栏监听服务（严禁 AccessibilityService，纯官方 NotificationListenerService）：
 *
 * 隐私与工程硬边界：
 * 1. 第一行代码零捕获守卫：未勾选的 App 直接 return，不读正文、不写日志、不进库、不碰网；
 * 2. 四字段全量提取：EXTRA_MESSAGES -> EXTRA_BIG_TEXT -> EXTRA_TEXT_LINES -> EXTRA_TITLE + EXTRA_TEXT；
 * 3. 空壳直接丢弃、残缺生成带 contentIntent【打开原消息】的待补全卡片、验证码天然隔离；
 * 4. 按机型 × 来源记录收到数 / 完整正文数 / 空壳数 / 残缺转截屏数 / 解析耗时。
 */
class GeoMindNotificationListener : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val replayFilter = NotificationReplayFilter()
    private val offlineRouter = HybridTaskParseRouter()
    private val captureQueue = Channel<QueuedCapture>(capacity = 32)
    private val connectionOwner = Any()

    private data class QueuedCapture(
        val input: FourFieldNotificationInput,
        val extracted: NotificationExtractionResult,
        val generation: Long,
        val metricsGeneration: Long,
        val metricName: String,
        val startNs: Long,
        val contentIntent: PendingIntent?, val trace: Token?
    )

    override fun onCreate() {
        super.onCreate()
        NotificationCaptureStore.ensureLoaded(applicationContext)
        NotificationCaptureStore.refreshSystemAccess(applicationContext)
        serviceScope.launch {
            // A stale flow collector must not dequeue and discard a newly authorized item.
            for (capture in captureQueue) {
                NotificationCaptureStore.processCapture(capture.generation) { parseCapture(capture) } ?: flowTrace.mark(capture.trace, Step.REVOKED)
            }
        }
    }

    private var discovery: kotlinx.coroutines.Job? = null

    // Rankings can arrive after the notification. Recheck only active, authorized metadata.
    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) {
        super.onNotificationRankingUpdate(rankingMap)
        scheduleDiscovery()
    }

    private fun scheduleDiscovery() {
        if (discovery?.isActive == true) return
        discovery = serviceScope.launch {
            kotlinx.coroutines.delay(750)
            val store = NotificationCaptureStore
            synchronized(store) {
                if (!store.ownsListenerConnection(connectionOwner) || store.isClearing ||
                    !store.refreshSystemAccess(applicationContext)) return@synchronized
                val config = store.config.value
                if (!config.masterListenEnabled) return@synchronized
                config.allApps().filter { it.id in setOf("qq", "wechat") && it.packages.any(config::isPackageAllowed) }
                    .forEach { store.mergeActiveTitlesForApp(it.id, it.packages) }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationCaptureStore.ensureLoaded(applicationContext)
        NotificationCaptureStore.listenerConnected(applicationContext, connectionOwner, ::readActiveConversationCandidates)
        scheduleDiscovery()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationCaptureStore.listenerDisconnected(applicationContext, connectionOwner)
    }

    override fun onDestroy() {
        super.onDestroy()
        NotificationCaptureStore.listenerDisconnected(applicationContext, connectionOwner)
        serviceScope.cancel()
        captureQueue.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankings: RankingMap?) {
        val pkg = sbn?.packageName ?: return
        NotificationCaptureStore.ensureLoaded(applicationContext)
        if (!NotificationCaptureStore.ownsListenerConnection(connectionOwner)) return
        val store = NotificationCaptureStore
        val notification = sbn.notification ?: return
        val startNs = System.nanoTime()
        val generation = store.generation
        var trace: Token? = null
        val inputs = try {
            synchronized(store) {
                val config = store.config.value
                if (store.isClearing || !store.ownsListenerConnection(connectionOwner) ||
                    generation != store.generation || !config.isPackageAllowed(pkg)) return
                // The OS may have revoked access before our disconnection callback is delivered.
                if (!store.refreshSystemAccess(applicationContext)) return
                trace = flowTrace.begin(when (com.geomind.app.engine.FollowedChatApp.forPackage(pkg)) {
                    com.geomind.app.engine.FollowedChatApp.QQ -> Entry.QQ
                    com.geomind.app.engine.FollowedChatApp.WECHAT -> Entry.WECHAT
                    else -> Entry.OTHER_SELECTED_APP
                })
                val key = verifiedConversationKey(sbn, rankings, getSystemService(UserManager::class.java)) { step ->
                    flowTrace.mark(trace, step)
                    com.geomind.app.engine.FollowedChatApp.forPackage(pkg)?.let { store.discovery.record(it.appId, step) }
                }
                if (com.geomind.app.engine.FollowedChatApp.forPackage(pkg) != null) {
                    if (key == null) scheduleDiscovery()
                    else config.findAppByPackage(pkg)?.let {
                        store.recordVerifiedCandidate(it.id, FollowedConversation("系统会话", ConversationMatch.EXACT, key))
                    }
                }
                AndroidCaptureReader.read(notification, pkg, sbn.postTime, config, store.guard, key, trace) { raw ->
                    if (key != null && raw != null) config.findAppByPackage(pkg)?.let {
                        flowTrace.mark(trace, Step.VERIFIED_CANDIDATE)
                        store.recordVerifiedCandidate(it.id, FollowedConversation(raw, ConversationMatch.EXACT, key))
                    }
                }
            }
        } catch (e: RuntimeException) {
            flowTrace.mark(trace, Step.READ_FAILED)
            Log.w("GeoMindNotification", "Could not read notification extras: " + e.javaClass.simpleName)
            null
        } ?: return

        flowTrace.mark(trace, Step.READER_RETURNED, inputs.size)
        inputs.forEach { input ->
            processMessage(input, notification, generation, startNs, trace)
        }
    }

    private fun processMessage(input: FourFieldNotificationInput, notification: Notification, generation: Long, startNs: Long, trace: Token?) {
        val pkg = input.packageName
        val config = NotificationCaptureStore.config.value
        val extracted = NotificationFourFieldExtractor.extract(input, config, androidEnvelope = true) ?: run { flowTrace.mark(trace, Step.FILTERED); return }
        val metricsGeneration = NotificationCaptureStore.metricsGeneration
        val fingerprint = "$generation|$pkg|${input.conversationKey ?: cleanConversationTitle(extracted.title)}"
        val sourceMetricName = config.findAppByPackage(pkg)
            ?.displayName?.substringBefore("（") ?: pkg

        when (extracted.outcome) {
            ExtractionOutcome.DROPPED_SENSITIVE_OTP -> { flowTrace.mark(trace, Step.FILTERED); return }

            ExtractionOutcome.EMPTY_SHELL -> {
                flowTrace.mark(trace, Step.EMPTY_SHELL)
                if (extracted.hasHiddenMessages && !replayFilter.duplicate(fingerprint, extracted.title, null, android.os.SystemClock.elapsedRealtime())) {
                    addCompletionCard(input, extracted, notification.contentIntent, generation)
                }
                NotificationCaptureStore.recordMetric(
                    generation, metricsGeneration,
                    sourceName = sourceMetricName,
                    isEmptyShell = true, isTruncated = extracted.hasHiddenMessages
                )
                return
            }

            ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION -> {
                flowTrace.mark(trace, Step.PARTIAL_BODY)
                if (replayFilter.duplicate(fingerprint, extracted.mergedText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) { flowTrace.mark(trace, Step.DUPLICATE); return }
                NotificationCaptureStore.recordMetric(
                    generation, metricsGeneration,
                    sourceName = sourceMetricName,
                    isTruncated = true
                )
                addCompletionCard(input, extracted, notification.contentIntent, generation)
                return
            }

            ExtractionOutcome.COMPLETE_BODY -> {
                if (replayFilter.duplicate(fingerprint, extracted.parsingText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) { flowTrace.mark(trace, Step.DUPLICATE); return }
                if (extracted.hasHiddenMessages || extracted.possiblePreview) addCompletionCard(input, extracted, notification.contentIntent, generation)
                val capture = QueuedCapture(
                    input, extracted, generation, metricsGeneration, sourceMetricName, startNs, notification.contentIntent, trace
                )
                if (captureQueue.trySend(capture).isFailure) {
                    flowTrace.mark(trace, Step.QUEUE_FULL)
                    NotificationCaptureStore.recordMetric(
                        generation, metricsGeneration, sourceMetricName,
                        isCompleteBody = true, isTruncated = extracted.hasHiddenMessages, queueFull = true
                    )
                } else flowTrace.mark(trace, Step.QUEUED)
            }
        }
    }

    private suspend fun parseCapture(capture: QueuedCapture) {
        val (input, extracted, generation, metricsGeneration, source, startNs, contentIntent, trace) = capture
        val ticket = CaptureTicket(generation, input.packageName, input.conversationKey)
        if (!NotificationCaptureStore.canContinueParsing(ticket)) { flowTrace.mark(trace, Step.REVOKED); return }
        try {
            val timestamp = input.trustedSendTime()
            com.geomind.app.engine.CancelledSessionRestore.notice(extracted.parsingText, extracted.sourceLabel,
                timestamp.takeUnless { extracted.possiblePreview })?.let {
                publish(capture, listOf(it))
                return
            }
            // 单独的补充字段只进入本地待核对队列，避免通用解析将其建成新事项。
            if (!input.conversationKey.isNullOrBlank() && !extracted.possiblePreview) {
                val fragment = ConversationCompletion.fragment(extracted.parsingText, extracted.sourceLabel, timestamp)
                if (fragment != null) {
                    flowTrace.mark(trace, Step.LOCAL_COMPLETION)
                    publish(capture, listOf(fragment))
                    return
                }
            }
            val db = GeoMindDatabase.getInstance(applicationContext)
            val activeTasks = db.taskDao().getProposalTasks()
            val allPlaces = db.placeDao().getAllPlaces()
            if (!NotificationCaptureStore.canContinueParsing(ticket)) { flowTrace.mark(trace, Step.REVOKED); return }
            val connection = NotificationCloudSettings.connection(applicationContext)
            val reference = input.referenceTime(extracted)
            val result = (connection?.router ?: offlineRouter).parseTraced(
                extracted.parsingText, extracted.sourceLabel, timestamp, activeTasks, allPlaces,
                cloudBody = extracted.cloudBody,
                polish = com.geomind.app.service.LocalAssistSettings.prefs(applicationContext).getBoolean("polish", false),
                assist = com.geomind.app.service.LocalAssistSettings.model(applicationContext),
                probe = trace?.let { t -> { s, n -> flowTrace.mark(t, s, n) } },
                referenceTimestampMillis = reference,
                allowCloud = com.geomind.app.engine.CloudPermission(
                    allowed = { connection != null && NotificationCaptureStore.canContinueParsing(ticket,
                        NotificationCloudSettings.isCurrent(connection)) },
                    onSend = {
                        if (connection == null || !NotificationCloudSettings.publishIfCurrent(connection) {
                            synchronized(NotificationCaptureStore) {
                                val authorized = NotificationCaptureStore.refreshSystemAccess(applicationContext) &&
                                    NotificationCaptureStore.canContinueParsing(ticket)
                                if (!authorized) throw java.io.IOException("会话授权已撤销")
                                NotificationCaptureStore.guard.observeSend(authorized)
                            }
                        }) throw java.io.IOException("云解析授权已撤销")
                    }
                )
            )
            // A cancelled request must not be transformed into a fresh offline publication.
            if (!NotificationCaptureStore.canContinueParsing(ticket,
                    connection == null || NotificationCloudSettings.isCurrent(connection))) { flowTrace.mark(trace, Step.REVOKED); return }
            publish(capture, result.proposals) {
                connection == null || NotificationCloudSettings.isCurrent(connection)
            }
            if (connection != null && result.fallbackReason != null && !extracted.hasHiddenMessages) {
                NotificationCloudSettings.publishIfCurrent(connection) {
                    addCompletionCard(input, extracted, contentIntent, generation, manualReview = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            flowTrace.mark(trace, Step.FAILED)
            Log.w("GeoMindNotification", "Could not parse notification: ${e.javaClass.simpleName}")
        } finally {
            NotificationCaptureStore.recordMetric(
                generation, metricsGeneration, source, isCompleteBody = true,
                isTruncated = extracted.hasHiddenMessages, latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            )
        }
    }

    private suspend fun publish(
        capture: QueuedCapture, proposals: List<ParsedProposalItem>, connectionCurrent: () -> Boolean = { true }
    ) {
        flowTrace.mark(capture.trace, if (proposals.isEmpty()) Step.NO_RESULT else Step.RESULT, proposals.size)
        if (proposals.isEmpty()) return
        val pkg = capture.input.packageName
        val title = capture.extracted.title
        val stamp = capture.input.messageTimestampMillis ?: capture.input.postTimeMillis
        val baseId = NotificationInbox.fingerprint(pkg, capture.extracted.parsingText, stamp, capture.input.conversationKey)
        val now = System.currentTimeMillis()
        val entries = proposals.mapIndexed { index, proposal ->
            NotificationInbox.entry("$baseId-$index", pkg, title, now, proposal, capture.input.conversationKey)
        }
        val store = NotificationCaptureStore
        val inserted = NotificationInbox.publish(
            GeoMindDatabase.getInstance(applicationContext), entries, now,
            onInserted = { inserted ->
                store.rememberPreview(inserted, capture.extracted.mergedText, capture.generation)
            }
        ) {
            store.canContinueParsing(CaptureTicket(capture.generation, pkg, capture.input.conversationKey), connectionCurrent())
        }
        flowTrace.mark(capture.trace, when { inserted == null -> Step.REVOKED; inserted == 0 -> Step.NO_NEW_ROW; else -> Step.COMMITTED }, inserted ?: 0)
    }

    private fun addCompletionCard(
        input: FourFieldNotificationInput,
        extracted: NotificationExtractionResult,
        contentIntent: PendingIntent?,
        generation: Long,
        manualReview: Boolean = false
    ) {
        NotificationCaptureStore.addIncompleteCard(
            IncompleteNotificationCard(
                id = System.nanoTime(), sourceLabel = extracted.sourceLabel, packageName = input.packageName,
                snippet = extracted.mergedText, contentIntent = contentIntent,
                receivedAtMillis = input.postTimeMillis, notificationTitle = extracted.title,
                hiddenMessages = extracted.hasHiddenMessages, manualReview = manualReview,
                truncated = extracted.outcome == ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION,
                conversationKey = input.conversationKey
            ),
            expectedGeneration = generation
        )
    }

    private fun readActiveConversationCandidates(packages: Set<String>, trace: Token?, report: (Step) -> Unit): List<FollowedConversation> {
        fun mark(step: Step) {
            flowTrace.mark(trace, step)
            report(step)
        }
        val active = runCatching { activeNotifications }.getOrNull() ?: run { mark(Step.REFRESH_READ_FAILED); return emptyList() }
        val rankings = runCatching { currentRanking }.getOrNull() ?: run { mark(Step.REFRESH_READ_FAILED); return emptyList() }
        val users = getSystemService(UserManager::class.java)
        val config = NotificationCaptureStore.config.value
        val selected = active.filter { it.packageName in packages && config.isPackageAllowed(it.packageName) }
        if (selected.isEmpty()) mark(Step.NO_ACTIVE_MATCH)
        return selected.asSequence()
            .mapNotNull { entry ->
                runCatching {
                    val key = verifiedConversationKey(entry, rankings, users) { mark(it) } ?: return@runCatching null
                    val title = AndroidCaptureReader.candidate(entry.notification, entry.packageName, config)
                    flowTrace.mark(trace, if (title == null) Step.MISSING_TITLE else Step.VERIFIED_CANDIDATE)
                    FollowedConversation(title ?: "系统会话", ConversationMatch.EXACT, key)
                }.onFailure { mark(Step.REFRESH_READ_FAILED) }.getOrNull()
            }.toList()
    }
}
