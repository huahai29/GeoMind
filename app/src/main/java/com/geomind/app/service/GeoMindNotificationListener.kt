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
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationFourFieldExtractor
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

    private val localParser by lazy { LocalTaskParser() }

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
        val fingerprint = "$generation|$pkg"
        val sourceMetricName = MonitoredAppCatalog.findByPackage(pkg, config.dynamicDefaultSmsPackage)
            ?.displayName?.substringBefore("（") ?: pkg

        when (extracted.outcome) {
            ExtractionOutcome.DROPPED_SENSITIVE_OTP,
            ExtractionOutcome.FILTERED_BY_QQ_KEYWORD -> return

            ExtractionOutcome.EMPTY_SHELL -> {
                NotificationCaptureStore.recordMetric(
                    generation, metricsGeneration,
                    sourceName = sourceMetricName,
                    isEmptyShell = true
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
                NotificationCaptureStore.addIncompleteCard(
                    IncompleteNotificationCard(
                        id = System.nanoTime(),
                        sourceLabel = extracted.sourceLabel,
                        packageName = pkg,
                        snippet = extracted.mergedText.take(120),
                        contentIntent = notification.contentIntent,
                        receivedAtMillis = input.postTimeMillis,
                        notificationTitle = extracted.title
                    ),
                    expectedGeneration = generation
                )
                return
            }

            ExtractionOutcome.COMPLETE_BODY -> {
                if (replayFilter.duplicate(fingerprint, extracted.mergedText, input.messageTimestampMillis, android.os.SystemClock.elapsedRealtime())) return
                val appContext = applicationContext
                serviceScope.launch {
                    try {
                        val db = GeoMindDatabase.getInstance(appContext)
                        val activeTasks = db.taskDao().getActiveTasks()
                        val allPlaces = db.placeDao().getAllPlaces()
                        val proposals = localParser.parse(
                            rawText = extracted.mergedText,
                            sourceApp = extracted.sourceLabel,
                            messageTimestampMillis = input.messageTimestampMillis.takeIf {
                                extracted.extractedFieldUsed == "EXTRA_MESSAGES"
                            },
                            activeTasks = activeTasks,
                            knownPlaces = allPlaces
                        )
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        NotificationCaptureStore.recordMetric(
                            generation, metricsGeneration,
                            sourceName = sourceMetricName,
                            isCompleteBody = true,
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
                    } catch (_: Exception) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        NotificationCaptureStore.recordMetric(
                            generation, metricsGeneration,
                            sourceName = sourceMetricName,
                            isCompleteBody = true,
                            latencyMs = elapsedMs
                        )
                    }
                }
            }
        }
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
        val messageList = messages.map { msg ->
            val sender = msg.person?.name?.toString()?.takeIf { it.isNotBlank() }
            val content = msg.text?.toString()?.trim().orEmpty()
            if (sender != null) "$sender：$content" else content
        }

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
        return base.splitMessages(messageList.zip(messages.map { it.timestamp }))
    }

}
