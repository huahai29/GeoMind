package com.geomind.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.GeoMindApplication
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.data.entity.SourceType
import com.geomind.app.domain.ParseImportUseCase
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ScreenshotOcrEngine
import com.geomind.app.engine.distinctProposals
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.NotificationInbox
import com.geomind.app.service.ShareImports
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

@dagger.hilt.android.lifecycle.HiltViewModel
internal class ImportViewModel @javax.inject.Inject constructor(private val session: ActivitySession) : AndroidViewModel(session.application) {
    private val db = session.db
    private val repository = session.repository
    private val localParser = session.localParser
    private val taskWrites = session.taskWrites
    private val imports = session.imports
    private val ocrImports = session.ocrImports
    private val _toastMessage = session._toastMessage
    private val _pendingProposals = session._pendingProposals
    private val inbox = db.notificationInboxDao()
    private val shareImports = db.shareImportDao()
    private var shareProcessingAllowed = false

    private val parseImport = ParseImportUseCase(getApplication(), localParser)
    private val screenshotOcrEngine = ScreenshotOcrEngine()
    val isOcrImportActive = ocrImports.active
    private val _isParsing = MutableStateFlow(false)
    val isParsing: StateFlow<Boolean> = _isParsing.asStateFlow()

    private val _parsingStatusText = MutableStateFlow<String?>(null)
    val parsingStatusText: StateFlow<String?> = _parsingStatusText.asStateFlow()

    init {
        NotificationCaptureStore.ensureLoaded(getApplication())
        viewModelScope.launch(Dispatchers.IO) { NotificationCloudSettings.connection(getApplication()) }
        observeNotificationInbox()
        observeShareDrafts()
    }

    private fun observeNotificationInbox() {
        viewModelScope.launch {
            val store = NotificationCaptureStore
            combine(inbox.observePending(), store.hasSystemAccess, store.config) { _, _, _ -> Unit }.collect {
                taskWrites.withLock {
                    val previous = _pendingProposals.value
                    val existing = previous.associateBy { it.operationId }
                    val cutoff = System.currentTimeMillis() - NotificationInbox.RETENTION_MS
                    val persisted = if (!store.hasSystemAccess.value) emptyList() else inbox.pending()
                        .asSequence()
                        .filter { it.receivedAt >= cutoff && store.config.value.allowsNotification(it.packageName, it.notificationTitle) }
                        .sortedWith(compareBy({ it.receivedAt }, { it.id }))
                        .toList()
                        .mapNotNull { entry ->
                            existing[entry.id] ?: try {
                                NotificationInbox.restore(db, entry)
                                    ?.copy(notificationBody = store.previewBody(entry.id))
                            } catch (e: org.json.JSONException) {
                                inbox.consume(entry.id)
                                null
                            } catch (e: IllegalArgumentException) {
                                inbox.consume(entry.id)
                                null
                            }
                        }
                    val byId = persisted.associateBy { it.operationId }
                    val retained = previous.filter { it.sourceType != SourceType.NOTIFICATION || it.operationId in byId }
                    _pendingProposals.value = retained + persisted.filter { it.operationId !in existing }
                }
            }
        }
    }

    fun refreshNotificationAccess() {
        NotificationCaptureStore.requestConnection(getApplication())
        val granted = NotificationCaptureStore.refreshSystemAccess(getApplication())
        if (TaskReminderScheduler.canScheduleExactAlarms(getApplication()) && TaskReminderScheduler.needsExactPermission.value)
            rescheduleAllRemindersNow()
        viewModelScope.launch {
            taskWrites.withLock { NotificationCaptureStore.pruneInbox(getApplication(), granted) }
        }
    }

    private fun observeShareDrafts() {
        viewModelScope.launch {
            shareImports.observeDrafts().collect {
                taskWrites.withLock {
                    val entries = shareImports.drafts()
                    val previous = _pendingProposals.value
                    val ids = entries.mapTo(hashSetOf()) { it.id }
                    val existing = previous.mapTo(hashSetOf()) { it.operationId }
                    val fresh = entries.filter { it.id !in existing }.mapNotNull { entry ->
                        try {
                            ShareImports.restore(db, entry)
                        } catch (e: org.json.JSONException) {
                            shareImports.consume(entry.id)
                            null
                        } catch (e: IllegalArgumentException) {
                            shareImports.consume(entry.id)
                            null
                        }
                    }
                    _pendingProposals.value = previous.filter { it.importSessionId == null || it.operationId in ids } + fresh
                }
            }
        }
    }

    internal fun acceptShare(id: String, text: String?, uris: List<Uri>, authorized: Boolean) {
        if (text != null && text.length > ShareImports.MAX_SHARED_TEXT) {
            _toastMessage.value = "分享文本过长，请分段后重新分享"
            return
        }
        val items = uris.take(OcrBatchLimitPolicy.MAX_BATCH_IMAGES)
        if (text.isNullOrBlank() && items.isEmpty()) return
        if (items.size < uris.size) _toastMessage.value = "单次最多接收 9 张截图，已取前 9 张"
        val source = if (text != null) "系统分享文本" else "系统分享截屏"
        val encodedUris = if (items.isEmpty()) null else JSONArray(items.map(Uri::toString)).toString()
        viewModelScope.launch {
            try {
                shareImports.insert(ShareImportSession(id, source, text, encodedUris, System.currentTimeMillis()))
                if (authorized) imports.withLock { drainShareImports() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "暂时无法恢复分享，请重试"
            }
        }
    }

    internal fun resumeShares() {
        shareProcessingAllowed = true
        viewModelScope.launch {
            try {
                imports.withLock { drainShareImports() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "暂时无法恢复分享，请重试"
            }
        }
    }

    internal fun pauseShares() {
        shareProcessingAllowed = false
    }

    private suspend fun drainShareImports() {
        while (shareProcessingAllowed) {
            val share = shareImports.next() ?: return
            if (!shareProcessingAllowed) return
            val deliver: suspend (List<ParsedProposalItem>) -> Unit = { ShareImports.finish(db, share.id, it) }
            if (ShareImports.isExpired(share)) {
                deliver(emptyList())
                _toastMessage.value = "分享已过期，请重新分享"
                continue
            }
            val text = share.sharedText
            val parsed = if (text != null) {
                parseIncomingText(text, share.source, null, deliver)
            } else {
                val requested = ShareImports.imageUris(share)
                val readable = withContext(Dispatchers.IO) {
                    ShareImports.readableUris(requested) { value ->
                        getApplication<Application>().contentResolver.openInputStream(Uri.parse(value))?.use { true } == true
                    }
                }
                if (readable.size != requested.size) {
                    deliver(emptyList())
                    _toastMessage.value = "共享图片已失效，请在相册重新选择或从来源应用重新分享"
                    continue
                }
                if (!shareProcessingAllowed) return
                parseScreenshots(readable.map(Uri::parse), share.source, deliver)
            }
            if (!parsed) return
        }
    }

    private suspend fun enqueueProposals(proposals: List<ParsedProposalItem>) = taskWrites.withLock {
        currentCoroutineContext().ensureActive()
        val config = NotificationCaptureStore.config.value
        _pendingProposals.value = (_pendingProposals.value + proposals.filter(config::allowsProposal)).distinctProposals()
    }

    fun rescheduleAllRemindersNow() {
        viewModelScope.launch {
            try {
                TaskReminderScheduler.rescheduleAllActiveReminders(getApplication())
            } catch (error: CancellationException) {
                throw error
            } catch (_: RuntimeException) {
                _toastMessage.value = "部分闹钟未能重新调度，请检查权限后重试"
            }
        }
    }

    /**
     * 在端侧解析导入文本。没有明确发送时间时保留未知状态。
     */
    fun analyzeIncomingText(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long? = null
    ) {
        viewModelScope.launch {
            imports.withLock { parseIncomingText(rawText, sourceApp, messageTimestampMillis) }
        }
    }

    private suspend fun parseIncomingText(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?,
        deliver: suspend (List<ParsedProposalItem>) -> Unit = ::enqueueProposals
    ): Boolean {
        _isParsing.value = true
        _parsingStatusText.value = "端侧解析中…"
        try {
            val active = repository.activeTasks()
            val allPlaces = repository.allPlaces()
            val proposals = withContext(Dispatchers.Default) {
                localParser.pastedSegments(rawText, messageTimestampMillis).flatMap { segment ->
                    parseImport(segment.text, sourceApp, segment.sent, active, allPlaces, segment.reference)
                        .map { it.copy(sourceType = SourceType.SHARE_TEXT) }
                }.distinctProposals()
            }
            deliver(proposals)
            if (proposals.isEmpty()) {
                _toastMessage.value = "未识别到可执行的日程或变更事项"
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _toastMessage.value = "文字解析失败，请重试"
            return false
        } finally {
            _isParsing.value = false
            _parsingStatusText.value = null
        }
    }

    /**
     * Phase 2B：批量截屏端侧离线中文 OCR（上限 9 张）→ 按聊天时间条分段解析 → 汇总进入 Diff 确认队列
     * 严格区分截图时间与消息发送时间：仅当 OCR 明确识别出含日期的聊天时间条时传入时间戳，否则为 null。
     */
    fun analyzeScreenshotUris(
        uris: List<Uri>,
        sourcePrefix: String = "截屏离线OCR"
    ) {
        if (uris.isEmpty()) return
        ocrImports.submit { parseScreenshots(uris, sourcePrefix) }
    }

    fun cancelScreenshotImport() {
        ocrImports.cancel()
        _toastMessage.value = "已取消截图识别"
    }

    private suspend fun parseScreenshots(
        uris: List<Uri>, sourcePrefix: String, deliver: suspend (List<ParsedProposalItem>) -> Unit = ::enqueueProposals
    ): Boolean {
        _isParsing.value = true
        val ctx = getApplication<GeoMindApplication>()
        try {
            val ocrSummary = withContext(Dispatchers.IO) {
                screenshotOcrEngine.recognizeBatch(ctx, uris) { cur, total ->
                    _parsingStatusText.value = "端侧离线识字中 ($cur/$total)..."
                }
            }

            val active = repository.activeTasks()
            val allPlaces = repository.allPlaces()
            val allProposals = mutableListOf<ParsedProposalItem>()

            val segments = ocrSummary.items.flatMap { image -> image.segments.map { image to it } }
            segments.forEachIndexed { idx, (item, segment) ->
                _parsingStatusText.value = "解析消息 (${idx + 1}/${segments.size})..."
                val sourceLabel = if (ocrSummary.items.size > 1) {
                    "$sourcePrefix (${item.indexOneBased}/${item.totalInBatch})"
                } else {
                    sourcePrefix
                }
                val proposals = withContext(Dispatchers.Default) {
                    parseImport(
                        rawText = segment.cleanedText,
                        sourceApp = sourceLabel,
                        messageTimestampMillis = segment.extractedMessageTimestampMillis,
                        activeTasks = active,
                        knownPlaces = allPlaces,
                        referenceTimestampMillis = segment.referenceTimestampMillis
                    )
                }
                allProposals.addAll(proposals)
            }

            deliver(allProposals.distinctProposals())

            _toastMessage.value = buildString {
                if (ocrSummary.truncatedCount > 0) {
                    append("单次上限 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张，已处理前 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张；")
                }
                append("完成 ${ocrSummary.successCount}/${ocrSummary.items.size} 张端侧识字")
                if (ocrSummary.failedCount > 0) {
                    val firstErr = ocrSummary.items.firstOrNull { it.errorMessage != null }?.errorMessage
                    append("（${ocrSummary.failedCount} 张失败：${firstErr ?: "读取异常"}）")
                }
                if (allProposals.isNotEmpty()) {
                    append("，提取 ${allProposals.distinctProposals().size} 条待核对事项")
                } else if (ocrSummary.failedCount == 0) {
                    append("，未发现可执行日程或变更")
                }
            }
            return true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            _toastMessage.value = "批量截屏处理失败(${t.javaClass.simpleName})：${t.message ?: "请重试或改用真机测试"}"
            return false
        } finally {
            _isParsing.value = false
            _parsingStatusText.value = null
        }
    }

}
