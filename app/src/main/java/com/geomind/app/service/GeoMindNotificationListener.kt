package com.geomind.app.service

import android.app.Notification
import android.app.PendingIntent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.engine.ExtractionOutcome
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FourFieldNotificationInput
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationFourFieldExtractor
import com.geomind.app.engine.NotificationExtractionResult
import com.geomind.app.engine.referenceTime
import com.geomind.app.engine.trustedSendTime
import com.geomind.app.engine.splitMessages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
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
    private val listenerId = Any()

    private data class QueuedCapture(
        val input: FourFieldNotificationInput,
        val extracted: NotificationExtractionResult,
        val generation: Long,
        val metricsGeneration: Long,
        val metricName: String,
        val startNs: Long,
        val contentIntent: PendingIntent?
    )

    override fun onCreate() {
        super.onCreate()
        NotificationCaptureStore.ensureLoaded(applicationContext)
        NotificationCaptureStore.refreshSystemAccess(applicationContext)
        serviceScope.launch {
            NotificationCaptureStore.generationChanges.collectLatest { generation ->
                for (capture in captureQueue) {
                    if (capture.generation == generation) parseCapture(capture)
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationCaptureStore.ensureLoaded(applicationContext)
        NotificationCaptureStore.refreshSystemAccess(applicationContext)
        NotificationCaptureStore.listenerConnected(listenerId, ::readActiveConversationTitles)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationCaptureStore.listenerDisconnected(applicationContext, listenerId)
    }

    override fun onDestroy() {
        super.onDestroy()
        NotificationCaptureStore.listenerDisconnected(applicationContext, listenerId)
        serviceScope.cancel()
        captureQueue.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        NotificationCaptureStore.ensureLoaded(applicationContext)
        if (!NotificationCaptureStore.ownsConnection(listenerId) || !NotificationCaptureStore.hasSystemAccess.value) return
        val store = NotificationCaptureStore
        val notification = sbn.notification ?: return
        val startNs = System.nanoTime()
        val generation = store.generation
        val inputs = try {
            synchronized(store) {
                val config = store.config.value
                if (!store.hasSystemAccess.value || generation != store.generation || !config.isPackageAllowed(pkg)) return
                if (!store.refreshSystemAccess(applicationContext)) return
                val key = if (FollowedChatApp.forPackage(pkg) == null) null else
                    verifiedConversationKey(sbn, currentRanking, getSystemService(android.os.UserManager::class.java))
                val extras = notification.extras ?: return
                val summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
                val fields = CaptureMetadata(pkg, summary,
                    extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE), extras.containsKey(Notification.EXTRA_TITLE),
                    extras.containsKey(Notification.EXTRA_TITLE_BIG),
                    // MessagingStyle 的会话标题存放在此键，禁止提前反序列化 messages。
                    extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE) || extras.containsKey("android.hiddenConversationTitle"),
                    extras.containsKey(Notification.EXTRA_SUB_TEXT))
                val title = if (summary) null else conversationTitle(extras)
                store.guard.read(fields, title, config, conversationKey = key, discover = { raw ->
                    config.findAppByPackage(pkg)?.let { store.observeConversation(applicationContext, it.id, raw, key) }
                }) { readNotificationInput(notification, pkg, title, sbn.postTime, key) }
            }
        } catch (e: RuntimeException) {
            Log.w("GeoMindNotification", "Could not read notification extras: " + e.javaClass.simpleName)
            null
        } ?: return

        inputs.forEach { input ->
            processMessage(input, notification, generation, startNs)
        }
    }

    private fun processMessage(input: FourFieldNotificationInput, notification: Notification, generation: Long, startNs: Long) {
        val pkg = input.packageName
        val config = NotificationCaptureStore.config.value
        val extracted = NotificationFourFieldExtractor.extract(input, config) ?: return
        val metricsGeneration = NotificationCaptureStore.metricsGeneration
        val fingerprint = "$generation|$pkg|${input.conversationKey}|${cleanConversationTitle(extracted.title)}"
        val sourceMetricName = config.findAppByPackage(pkg)
            ?.displayName?.substringBefore("（") ?: pkg

        when (extracted.outcome) {
            ExtractionOutcome.DROPPED_SENSITIVE_OTP -> return

            ExtractionOutcome.EMPTY_SHELL -> {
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
                if (replayFilter.duplicate(fingerprint, extracted.mergedText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) return
                NotificationCaptureStore.recordMetric(
                    generation, metricsGeneration,
                    sourceName = sourceMetricName,
                    isTruncated = true
                )
                addCompletionCard(input, extracted, notification.contentIntent, generation)
                return
            }

            ExtractionOutcome.COMPLETE_BODY -> {
                if (replayFilter.duplicate(fingerprint, extracted.parsingText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) return
                if (extracted.hasHiddenMessages || extracted.possiblePreview) addCompletionCard(input, extracted, notification.contentIntent, generation)
                val capture = QueuedCapture(
                    input, extracted, generation, metricsGeneration, sourceMetricName, startNs, notification.contentIntent
                )
                if (captureQueue.trySend(capture).isFailure) {
                    NotificationCaptureStore.recordMetric(
                        generation, metricsGeneration, sourceMetricName,
                        isCompleteBody = true, isTruncated = extracted.hasHiddenMessages, queueFull = true
                    )
                }
            }
        }
    }

    private suspend fun parseCapture(capture: QueuedCapture) {
        val (input, extracted, generation, metricsGeneration, source, startNs, contentIntent) = capture
        val ticket = CaptureTicket(generation, input.packageName, extracted.title, input.conversationKey)
        if (!NotificationCaptureStore.canContinueParsing(ticket)) return
        try {
            val db = GeoMindDatabase.getInstance(applicationContext)
            val activeTasks = db.taskDao().getProposalTasks()
            val allPlaces = db.placeDao().getAllPlaces()
            if (!NotificationCaptureStore.canContinueParsing(ticket)) return
            val connection = NotificationCloudSettings.connection(applicationContext)
            val timestamp = input.trustedSendTime()
            val reference = input.referenceTime(extracted)
            val result = (connection?.router ?: offlineRouter).parse(
                extracted.parsingText, extracted.sourceLabel, timestamp, activeTasks, allPlaces,
                cloudBody = extracted.cloudBody,
                referenceTimestampMillis = reference,
                allowCloud = com.geomind.app.engine.CloudPermission(
                    allowed = { connection != null && NotificationCaptureStore.canContinueParsing(ticket,
                        NotificationCloudSettings.isCurrent(connection)) },
                    onSend = {
                        if (connection == null || !NotificationCloudSettings.publishIfCurrent(connection) {
                            synchronized(NotificationCaptureStore) {
                                val authorized = NotificationCaptureStore.canContinueParsing(ticket)
                                if (!authorized) throw java.io.IOException("会话授权已撤销")
                                NotificationCaptureStore.guard.observeSend(authorized)
                            }
                        }) throw java.io.IOException("云解析授权已撤销")
                    }
                )
            )
            if (!NotificationCaptureStore.canContinueParsing(ticket)) return
            if (connection != null && result.routeLayer == DeepSeekL2Parser.ROUTE_LAYER_L2) {
                publish(capture, result.proposals) { NotificationCloudSettings.isCurrent(connection) }
                if (!NotificationCloudSettings.isCurrent(connection)) {
                    val offline = offlineRouter.parse(
                        extracted.parsingText, extracted.sourceLabel, timestamp, activeTasks, allPlaces,
                        referenceTimestampMillis = reference
                    )
                    publish(capture, offline.proposals)
                }
            } else {
                publish(capture, result.proposals)
            }
            if (connection != null && result.fallbackReason != null && !extracted.hasHiddenMessages) {
                NotificationCloudSettings.publishIfCurrent(connection) {
                    addCompletionCard(input, extracted, contentIntent, generation, manualReview = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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
        if (proposals.isEmpty()) return
        val pkg = capture.input.packageName
        val title = capture.extracted.title
        val stamp = capture.input.messageTimestampMillis ?: capture.input.postTimeMillis
        val identity = capture.input.conversationKey ?: cleanConversationTitle(title)
        val baseId = NotificationInbox.fingerprint("$pkg|$identity", capture.extracted.parsingText, stamp)
        val now = System.currentTimeMillis()
        val entries = proposals.mapIndexed { index, proposal ->
            NotificationInbox.entry("$baseId-$index", pkg, title, now, proposal).copy(conversationKey = capture.input.conversationKey)
        }
        val store = NotificationCaptureStore
        NotificationInbox.publish(
            GeoMindDatabase.getInstance(applicationContext), entries, now,
            onInserted = { inserted ->
                store.rememberPreview(inserted, capture.extracted.mergedText, capture.generation)
            }
        ) {
            store.canContinueParsing(CaptureTicket(capture.generation, pkg, title, capture.input.conversationKey), connectionCurrent())
        }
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
                receivedAtMillis = input.postTimeMillis, notificationTitle = extracted.title, conversationKey = input.conversationKey,
                hiddenMessages = extracted.hasHiddenMessages, manualReview = manualReview,
                truncated = extracted.outcome == ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION
            ),
            expectedGeneration = generation
        )
    }

    private fun readActiveConversationTitles(packages: Set<String>): List<String> {
        val active = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        return active.asSequence()
            .filter { it.packageName in packages && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .mapNotNull { entry ->
                runCatching {
                    val title = entry.notification.extras?.let(::conversationTitle)
                    val key = if (FollowedChatApp.forPackage(entry.packageName) == null) null else
                        verifiedConversationKey(entry, currentRanking, getSystemService(android.os.UserManager::class.java))
                    if (key == null) title else {
                        val store = NotificationCaptureStore
                        store.config.value.findAppByPackage(entry.packageName)?.let {
                            store.observeConversation(applicationContext, it.id, title, key)
                        }
                        null
                    }
                }.getOrNull()
            }
            .toList()
    }

    private fun conversationTitle(extras: Bundle): String? =
        extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?.takeIf { cleanConversationTitle(it).isNotEmpty() }
            ?: extras.getCharSequence("android.hiddenConversationTitle")?.toString()?.takeIf { cleanConversationTitle(it).isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun readNotificationInput(
        notification: Notification,
        packageName: String,
        title: String?,
        postTimeMillis: Long,
        conversationKey: String?
    ): List<FourFieldNotificationInput>? {
        val extras = notification.extras ?: return null

        // 四字段全量提取
        val messagingStyle = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()
        val messages = messagingStyle?.messages.orEmpty().filter { !it.text.isNullOrBlank() }
        val messageList = messages.map { it.text?.toString()?.trim().orEmpty() to it.timestamp }

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString() }
            .orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        val base = FourFieldNotificationInput(
            packageName = packageName, title = title, text = text, bigText = bigText,
            textLines = textLines, postTimeMillis = postTimeMillis, conversationKey = conversationKey
        )
        return base.splitMessages(messageList)
    }
}
