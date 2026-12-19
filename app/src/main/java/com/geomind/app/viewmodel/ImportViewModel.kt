package com.geomind.app.viewmodel

import com.geomind.app.diagnostics.*
import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Metric
import com.geomind.app.performance.Outcome
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.GeoMindApplication
import com.geomind.app.data.DraftRepository
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.data.entity.SourceType
import com.geomind.app.domain.ParseImportUseCase
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ScreenshotOcrEngine
import com.geomind.app.engine.distinctProposals
import com.geomind.app.engine.isRestorationNotice
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.ImportCaptureGate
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

@dagger.hilt.android.lifecycle.HiltViewModel
internal class ImportViewModel @javax.inject.Inject constructor(
    private val session: ActivitySession,
    private val repository: TaskRepository,
    private val drafts: DraftRepository,
    private val localParser: LocalTaskParser,
    private val parseImport: ParseImportUseCase,
    private val screenshotOcrEngine: ScreenshotOcrEngine
) : AndroidViewModel(session.application) {
    private val importGate get() = NotificationCloudSettings.importGate
    private val taskWrites = session.taskWrites
    private val imports = session.imports
    private val ocrImports = session.ocrImports
    private val _toastMessage = session._toastMessage
    private val _pendingProposals = session._pendingProposals
    private var shareProcessingAllowed = false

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
            combine(drafts.observeNotifications(), store.hasSystemAccess, store.config) { _, _, _ -> Unit }.collect {
                taskWrites.withLock {
                    val previous = _pendingProposals.value
                    val existing = previous.associateBy { it.operationId }
                    val cutoff = System.currentTimeMillis() - NotificationInbox.RETENTION_MS
                    val persisted = if (!store.hasSystemAccess.value) emptyList() else drafts.notifications()
                        .asSequence()
                        .filter { it.receivedAt >= cutoff && store.config.value.allowsCapture(it.packageName, it.conversationKey) }
                        .sortedWith(compareBy({ it.receivedAt }, { it.id }))
                        .toList()
                        .mapNotNull { entry ->
                            existing[entry.id] ?: try {
                                drafts.restore(entry)
                                    ?.copy(notificationBody = store.previewBody(entry.id))
                            } catch (e: org.json.JSONException) {
                                drafts.consumeNotification(entry.id)
                                null
                            } catch (e: IllegalArgumentException) {
                                drafts.consumeNotification(entry.id)
                                null
                            }
                        }
                    val byId = persisted.associateBy { it.operationId }
                    val fresh = persisted.filter { it.operationId !in existing }
                    val next = previous.firstOrNull { it.sourceType == SourceType.NOTIFICATION && it.operationId in byId }
                        ?: fresh.firstOrNull()
                    val resolved = when {
                        next == null || next.targetTask != null -> null
                        next.isRestorationNotice -> store.resolveFragment(next, repository.proposalTasks())
                        next.routeLayer == ConversationCompletion.LAYER && next.pendingAction != null ->
                            store.resolveFragment(next, repository.activeTasks())
                        else -> null
                    }
                    // 查询期间用户可能刚修改了正在核对的时间或地点。仅替换仍未变化的原通知。
                    _pendingProposals.update { current ->
                        val retained = current.filter { it.sourceType != SourceType.NOTIFICATION || it.operationId in byId }
                        (retained + fresh).map { if (it === next && resolved != null) resolved else it }
                    }
                }
            }
        }
    }

    fun refreshNotificationAccess() {
        NotificationCaptureStore.requestConnection(getApplication(), foreground = true)
        val granted = NotificationCaptureStore.refreshSystemAccess(getApplication())
        if (TaskReminderScheduler.canScheduleExactAlarms(getApplication()) && TaskReminderScheduler.needsExactPermission.value)
            rescheduleAllRemindersNow()
        viewModelScope.launch {
            taskWrites.withLock { NotificationCaptureStore.pruneInbox(getApplication(), granted) }
        }
    }

    private fun observeShareDrafts() {
        viewModelScope.launch {
            drafts.observeDrafts().collect {
                taskWrites.withLock {
                    val entries = drafts.drafts()
                    val previous = _pendingProposals.value
                    val ids = entries.mapTo(hashSetOf()) { it.id }
                    val existing = previous.mapTo(hashSetOf()) { it.operationId }
                    val fresh = entries.filter { it.id !in existing }.mapNotNull { entry ->
                        try {
                            drafts.restore(entry)
                        } catch (e: org.json.JSONException) {
                            drafts.consume(entry.id)
                            null
                        } catch (e: IllegalArgumentException) {
                            drafts.consume(entry.id)
                            null
                        }
                    }
                    _pendingProposals.value = _pendingProposals.value.filter { it.importSessionId == null || it.operationId in ids } + fresh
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
        if (session.clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket(allowCloud = authorized)
        viewModelScope.launch {
            try {
                importGate.run(ticket) {
                    imports.withLock {
                        drafts.insert(ShareImportSession(id, source, text, encodedUris, System.currentTimeMillis()))
                        if (authorized) drainShareImports(ticket, cloudSessionId = id)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "暂时无法恢复分享，请重试"
            }
        }
    }

    internal fun resumeShares() {
        shareProcessingAllowed = true
        if (session.clearingLocalData) return
        // A disk-restored session never inherits a new grant by reopening the app.
        val ticket = NotificationCloudSettings.importTicket(allowCloud = false)
        viewModelScope.launch {
            try {
                importGate.run(ticket) { imports.withLock { drainShareImports(ticket) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "暂时无法恢复分享，请重试"
            }
        }
    }

    internal fun pauseShares() {
        shareProcessingAllowed = false
        importGate.invalidate()
    }

    private suspend fun drainShareImports(ticket: ImportCaptureGate.Ticket, cloudSessionId: String? = null) {
        while (shareProcessingAllowed && importGate.isCurrent(ticket)) {
            val share = drafts.next() ?: return
            if (!shareProcessingAllowed || !importGate.isCurrent(ticket)) return
            val perShare = if (share.id == cloudSessionId) ticket else ticket.copy(permittedAtEntry = false)
            val deliver: suspend (List<ParsedProposalItem>) -> Unit = {
                drafts.finish(share.id, it) { shareProcessingAllowed && importGate.isCurrent(ticket) }
            }
            if (ShareImports.isExpired(share)) {
                deliver(emptyList())
                _toastMessage.value = "分享已过期，请重新分享"
                continue
            }
            val text = share.sharedText
            val parsed = if (text != null) {
                parseIncomingText(text, share.source, null, perShare, deliver)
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
                if (!shareProcessingAllowed || !importGate.isCurrent(ticket)) return
                parseScreenshots(readable.map(Uri::parse), share.source, perShare, deliver)
            }
            if (!parsed) return
        }
    }

    private suspend fun enqueueProposals(
        ticket: ImportCaptureGate.Ticket, proposals: List<ParsedProposalItem>
    ) = taskWrites.withLock {
        currentCoroutineContext().ensureActive()
        if (!importGate.isCurrent(ticket)) return@withLock
        val config = NotificationCaptureStore.config.value
        val incoming = proposals.filter(config::allowsProposal)
        // 同批次已独立拆分。不能在下一次导入时再次合并或替换用户正在核对的队首。
        _pendingProposals.update { it.appendIncoming(incoming) }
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
        if (session.clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket()
        val trace = flowTrace.begin(Entry.PASTE)
        viewModelScope.launch {
            importGate.run(ticket) {
                imports.withLock { parseIncomingText(rawText, sourceApp, messageTimestampMillis, ticket, trace = trace, manual = true) }
            } ?: flowTrace.mark(trace, Step.REVOKED)
        }.invokeOnCompletion { if (it is CancellationException) flowTrace.mark(trace, Step.CANCELLED) }
    }

    private suspend fun parseIncomingText(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?,
        ticket: ImportCaptureGate.Ticket,
        deliver: suspend (List<ParsedProposalItem>) -> Unit = { enqueueProposals(ticket, it) },
        trace: Token? = flowTrace.begin(Entry.SHARED_TEXT), manual: Boolean = false
    ): Boolean {
        _isParsing.value = true
        _parsingStatusText.value = "端侧解析中…"
        try {
            val active = repository.proposalTasks()
            val allPlaces = repository.allPlaces()
            val proposals = withContext(Dispatchers.Default) {
                val useNow = manual && com.geomind.app.service.LocalAssistSettings
                    .prefs(getApplication()).getBoolean(com.geomind.app.service.LocalAssistSettings.REFERENCE, false)
                if (useNow && messageTimestampMillis == null) flowTrace.mark(trace, Step.REFERENCE_NOW)
                localParser.pastedSegments(rawText, messageTimestampMillis,
                    messageTimestampMillis ?: System.currentTimeMillis().takeIf { useNow }).also { flowTrace.mark(trace, Step.SEGMENTS, it.size) }.flatMap { segment ->
                    parseImport(segment.text, sourceApp, segment.sent, active, allPlaces, segment.reference, ticket, trace)
                        .map { it.copy(sourceType = SourceType.SHARE_TEXT) }
                }.distinctProposals()
            }
            deliver(proposals)
            finishImport(trace, proposals) { rawText }
            if (proposals.isEmpty()) {
                _toastMessage.value = "未识别到可执行的日程或变更事项"
            }
            return true
        } catch (e: CancellationException) {
            if (trace?.entry == Entry.SHARED_TEXT) flowTrace.mark(trace, Step.CANCELLED)
            throw e
        } catch (e: Exception) {
            flowTrace.mark(trace, Step.FAILED)
            if (trace?.sample == true) flowTrace.offer(trace, rawText, "解析失败（与未发现事项分开）")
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
        if (uris.isEmpty() || session.clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket()
        val trace = flowTrace.begin(Entry.SCREENSHOT)
        ocrImports.submit(onCancelled = { flowTrace.mark(trace, Step.CANCELLED) }) {
            importGate.run(ticket) { parseScreenshots(uris, sourcePrefix, ticket, trace = trace) } ?: flowTrace.mark(trace, Step.REVOKED)
        }
    }

    fun cancelScreenshotImport() {
        ocrImports.cancel()
        _toastMessage.value = "已取消截图识别"
    }

    private suspend fun parseScreenshots(
        uris: List<Uri>, sourcePrefix: String,
        ticket: ImportCaptureGate.Ticket,
        deliver: suspend (List<ParsedProposalItem>) -> Unit = { enqueueProposals(ticket, it) },
        trace: Token? = flowTrace.begin(Entry.SHARED_IMAGE)
    ): Boolean {
        _isParsing.value = true
        val ctx = getApplication<GeoMindApplication>()
        try {
            flowTrace.mark(trace, Step.OCR_INPUT, uris.size)
            if (trace?.photo == true) {
                val saved = uris.singleOrNull()?.let { u -> withContext(Dispatchers.IO) {
                    try { DiagnosticExports.retain(ctx, u, trace) } catch (e: java.io.IOException) { false }
                    catch (e: SecurityException) { false } catch (e: IllegalArgumentException) { false }
                } } == true
                flowTrace.mark(trace, if (saved) Step.PHOTO_RETAINED else Step.PHOTO_NOT_RETAINED)
            }
            val ocrSummary = Diagnostics.measure(Metric.OCR, {
                when {
                    it.failedCount == it.totalRequested -> Outcome.FAILED
                    it.failedCount > 0 -> Outcome.PARTIAL
                    it.successCount == 0 -> Outcome.EMPTY
                    else -> Outcome.OK
                }
            }) {
                withContext(Dispatchers.IO) {
                    screenshotOcrEngine.recognizeBatch(ctx, uris) { cur, total ->
                        _parsingStatusText.value = "端侧离线识字中 ($cur/$total)..."
                    }
                }
            }

            val active = repository.proposalTasks()
            val allPlaces = repository.allPlaces()
            val allProposals = mutableListOf<ParsedProposalItem>()

            flowTrace.mark(trace, Step.OCR_OK, ocrSummary.successCount)
            flowTrace.mark(trace, Step.OCR_FAILED, ocrSummary.failedCount)
            flowTrace.mark(trace, Step.OCR_TRUNCATED, ocrSummary.truncatedCount)
            val segments = ocrSummary.items.flatMap { image -> image.segments.map { image to it } }
            flowTrace.mark(trace, Step.SEGMENTS, segments.size)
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
                        referenceTimestampMillis = segment.referenceTimestampMillis,
                        ticket = ticket, trace = trace
                    )
                }
                allProposals.addAll(proposals)
            }

            val batch = allProposals.distinctProposals()
            deliver(batch)
            finishImport(
                trace, batch,
                allOcrFailed = ocrSummary.totalRequested > 0 && ocrSummary.failedCount == ocrSummary.totalRequested
            ) { segments.asSequence().map { it.second.cleanedText.take(4500) }.take(25).joinToString("\n").take(4500) }

            _toastMessage.value = buildString {
                if (ocrSummary.truncatedCount > 0) {
                    append("单次上限 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张，已处理前 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张；")
                }
                append("完成 ${ocrSummary.successCount}/${ocrSummary.items.size} 张端侧识字")
                if (ocrSummary.failedCount > 0) {
                    val firstErr = ocrSummary.items.firstOrNull { it.errorMessage != null }?.errorMessage
                    append("（${ocrSummary.failedCount} 张失败：${firstErr ?: "读取异常"}）")
                }
                if (batch.isNotEmpty()) {
                    append("，提取 ${batch.size} 条待核对事项")
                } else if (ocrSummary.failedCount == 0) {
                    append("，未发现可执行日程或变更")
                }
            }
            return true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                if (trace?.entry == Entry.SHARED_IMAGE) flowTrace.mark(trace, Step.CANCELLED)
                throw t
            }
            flowTrace.mark(trace, Step.FAILED)
            _toastMessage.value = "批量截屏处理失败(${t.javaClass.simpleName})：${t.message ?: "请重试或改用真机测试"}"
            return false
        } finally {
            _isParsing.value = false
            _parsingStatusText.value = null
        }
    }
}
