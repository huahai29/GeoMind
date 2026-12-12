package com.geomind.app.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.SourceType
import com.geomind.app.engine.ExtractionOutcome
import com.geomind.app.engine.FourFieldNotificationInput
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationFourFieldExtractor
import com.geomind.app.engine.NotificationExtractionResult
import com.geomind.app.engine.parsingTimestamp
import com.geomind.app.engine.splitMessages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.geomind.app.engine.NotificationReplayFilter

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

    override fun onCreate() {
        super.onCreate()
        NotificationCaptureStore.ensureLoaded(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationCaptureStore.ensureLoaded(applicationContext)
        NotificationCaptureStore.setListenerConnected(true)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationCaptureStore.setListenerConnected(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        NotificationCaptureStore.setListenerConnected(false)
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        NotificationCaptureStore.ensureLoaded(applicationContext)
        val generation = NotificationCaptureStore.generation
        val config = NotificationCaptureStore.config.value

        // 第一行硬守卫：凡未勾选的 App 直接 return 丢弃（零读取、零日志、零入库、零联网）
        if (!config.isPackageAllowed(pkg)) return

        val notification = sbn.notification ?: return
        val startNs = System.nanoTime()
        val inputs = try {
            readNotificationInput(notification, pkg, sbn.postTime)
        } catch (e: RuntimeException) {
            // Do not log notification content or exception messages from the sender.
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
        val fingerprint = "$generation|$pkg|${extracted.title.replace(QQ_COUNTER, "")}"
        val sourceMetricName = MonitoredAppCatalog.findByPackage(pkg, config.dynamicDefaultSmsPackage)
            ?.displayName?.substringBefore("（") ?: pkg

        when (extracted.outcome) {
            ExtractionOutcome.DROPPED_SENSITIVE_OTP,
            ExtractionOutcome.FILTERED_BY_QQ_KEYWORD -> return

            ExtractionOutcome.EMPTY_SHELL -> {
                if (extracted.hasHiddenMessages && !replayFilter.duplicate(fingerprint, extracted.title, null, android.os.SystemClock.elapsedRealtime())) {
                    addCompletionCard(input, extracted, notification, generation)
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
                addCompletionCard(input, extracted, notification, generation)
                return
            }

            ExtractionOutcome.COMPLETE_BODY -> {
                if (replayFilter.duplicate(fingerprint, extracted.mergedText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) return
                if (extracted.hasHiddenMessages) addCompletionCard(input, extracted, notification, generation)
                val appContext = applicationContext
                serviceScope.launch {
                    try {
                        val db = GeoMindDatabase.getInstance(appContext)
                        val activeTasks = db.taskDao().getActiveTasks()
                        val allPlaces = db.placeDao().getAllPlaces()
                        if (NotificationCaptureStore.generation != generation) return@launch
                        val connection = NotificationCloudSettings.connection(appContext)
                        if (NotificationCaptureStore.generation != generation) return@launch
                        val timestamp = input.parsingTimestamp(extracted)
                        val result = (connection?.router ?: offlineRouter).parse(
                            extracted.mergedText, extracted.sourceLabel, timestamp, activeTasks, allPlaces
                        ) {
                            NotificationCaptureStore.generation == generation && connection != null &&
                                NotificationCloudSettings.isCurrent(connection)
                        }
                        val proposals = if (connection != null && !NotificationCloudSettings.isCurrent(connection)) {
                            offlineRouter.parse(extracted.mergedText, extracted.sourceLabel, timestamp, activeTasks, allPlaces).proposals
                        } else result.proposals
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        NotificationCaptureStore.recordMetric(
                            generation, metricsGeneration,
                            sourceName = sourceMetricName,
                            isCompleteBody = true,
                            isTruncated = extracted.hasHiddenMessages,
                            latencyMs = elapsedMs
                        )
                        if (proposals.isNotEmpty()) {
                            NotificationCaptureStore.pushIncomingProposals(
                                proposals.map {
                                    it.copy(sourceType = SourceType.NOTIFICATION, notificationPackage = pkg, notificationTitle = extracted.title)
                                },
                                expectedGeneration = generation
                            )
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        Log.w("GeoMindNotification", "Could not parse notification: ${error.javaClass.simpleName}")
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        NotificationCaptureStore.recordMetric(
                            generation, metricsGeneration,
                            sourceName = sourceMetricName,
                            isCompleteBody = true,
                            isTruncated = extracted.hasHiddenMessages,
                            latencyMs = elapsedMs
                        )
                    }
                }
            }
        }
    }

    private fun addCompletionCard(
        input: FourFieldNotificationInput,
        extracted: NotificationExtractionResult,
        notification: Notification,
        generation: Long
    ) {
        NotificationCaptureStore.addIncompleteCard(
            IncompleteNotificationCard(
                id = System.nanoTime(), sourceLabel = extracted.sourceLabel, packageName = input.packageName,
                snippet = extracted.mergedText.take(120), contentIntent = notification.contentIntent,
                receivedAtMillis = input.postTimeMillis, notificationTitle = extracted.title,
                hiddenMessages = extracted.hasHiddenMessages
            ),
            expectedGeneration = generation
        )
    }

    private fun readNotificationInput(
        notification: Notification,
        packageName: String,
        postTimeMillis: Long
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
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        val base = FourFieldNotificationInput(
            packageName = packageName, title = title, text = text, bigText = bigText,
            textLines = textLines, postTimeMillis = postTimeMillis
        )
        return base.splitMessages(messageList)
    }

    private companion object {
        val QQ_COUNTER = Regex("""[（(]\s*\d+\s*条(?:新消息)?\s*[）)]""")
    }
}
