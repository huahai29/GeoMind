package com.geomind.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.geomind.app.GeoMindApplication
import com.geomind.app.data.TaskWrite
import com.geomind.app.data.entity.TaskWriteReceipt
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.UserFeedbackAction
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocationUpdate
import com.geomind.app.engine.WalkingRouteInputs
import com.geomind.app.engine.classifyLocationUpdate
import com.geomind.app.engine.walkingRouteRequest
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.engine.OcrImportCoordinator
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PrivacyMasker
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.distinctProposals
import com.geomind.app.engine.matchesImport
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.engine.ScreenshotOcrEngine
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.TaskUpdateResult
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.withReviewedDeadline
import kotlinx.coroutines.CancellationException
import com.geomind.app.engine.WalkLegMetrics
import com.geomind.app.service.AmapWalkingRouteService
import com.geomind.app.service.AmapStatus
import com.geomind.app.service.IncompleteNotificationCard
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationInbox
import com.geomind.app.service.ShareImports
import com.geomind.app.service.ImportCaptureGate
import com.geomind.app.data.entity.ShareImportSession
import org.json.JSONArray
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.CloudRelayQuotaException
import com.geomind.app.service.NotificationSourceMetrics
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PrivacyToggleState(
    val masterListenEnabled: Boolean = true,
    val allowSmsDelivery: Boolean = true,
    val allowStudyApps: Boolean = true,
    val allowQqGroup: Boolean = true,
    val allowWeChatPrivate: Boolean = false
)

class GeoMindViewModel(application: Application) : AndroidViewModel(application) {

    private val db = (application as GeoMindApplication).database
    private val taskDao = db.taskDao()
    private val revisionDao = db.taskRevisionDao()
    private val placeDao = db.placeDao()
    private val logDao = db.captureLogDao()
    private val receiptDao = db.taskWriteReceiptDao()
    private val inbox = db.notificationInboxDao()
    private val shareImports = db.shareImportDao()
    private var shareProcessingAllowed = false
    private var clearingLocalData = false
    private val importGate get() = NotificationCloudSettings.importGate

    private val masker = PrivacyMasker()
    private val localParser = LocalTaskParser(masker)
    private val screenshotOcrEngine = ScreenshotOcrEngine()
    private val routeEngine = RouteDetourEngine()
    private val amapAccess = getApplication<GeoMindApplication>().amapAccess
    private val amapRouteService = AmapWalkingRouteService(amapAccess)
    val amapStatus = amapAccess.status

    val pendingReminderIds = db.reminderChangeDao().observePendingTaskIds()
        .map { it.toSet() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val tasks: StateFlow<List<TaskEntity>> = taskDao.observeAllTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val places: StateFlow<List<PlaceEntity>> = placeDao.observeAllPlaces()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentRevisions: StateFlow<List<TaskRevisionEntity>> = revisionDao.observeRecentRevisions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val captureLogs: StateFlow<List<CaptureLogEntity>> = logDao.observeLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 待确认的变更/新建提议列表（弹出 Diff 确认弹窗）
    private val _pendingProposals = MutableStateFlow<List<ParsedProposalItem>>(emptyList())
    val pendingProposals: StateFlow<List<ParsedProposalItem>> = _pendingProposals.asStateFlow()
    private val _isConfirming = MutableStateFlow(false)
    val isConfirming = _isConfirming.asStateFlow()
    val addDialogOpen = androidx.compose.runtime.mutableStateOf(false)
    private val _savingManual = MutableStateFlow(false)
    val savingManual = _savingManual.asStateFlow()
    private val taskWrites = Mutex()
    private val imports = Mutex()
    private val ocrImports = OcrImportCoordinator(viewModelScope, imports)
    val isOcrImportActive = ocrImports.active

    // 自选待办路线规划状态
    private val _selectedTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedTaskIds: StateFlow<Set<Long>> = _selectedTaskIds.asStateFlow()

    private val _selectedDestinationId = MutableStateFlow<Long?>(null)
    val selectedDestinationId: StateFlow<Long?> = _selectedDestinationId.asStateFlow()

    // 厦大翔安校区的高德地图 POI（GCJ-02）。
    private val demoStart = GeoPoint("演示起点 · 厦大翔安校区", 24.608429, 118.309669)
    private val _currentLocation = MutableStateFlow(demoStart)
    val currentLocation: StateFlow<GeoPoint> = _currentLocation.asStateFlow()
    private val routeStart = MutableStateFlow(demoStart)
    private var hasGpsFix = false

    // Phase 3A：高德步行路网矩阵缓存与刷新状态
    private val _walkMatrix = MutableStateFlow<Map<String, WalkLegMetrics>>(emptyMap())
    private val _isRefreshingRoute = MutableStateFlow(false)
    private var roadNetworkRefresh: Job? = null
    private var locationRefresh: Job? = null
    val isRefreshingRoute: StateFlow<Boolean> = _isRefreshingRoute.asStateFlow()
    private val _routeNotice = MutableStateFlow<String?>(null)
    val routeNotice: StateFlow<String?> = _routeNotice.asStateFlow()

    private val _isLocating = MutableStateFlow(false)
    val isLocating: StateFlow<Boolean> = _isLocating.asStateFlow()

    private data class RouteInputs(
        val allTasks: List<TaskEntity>,
        val allPlaces: List<PlaceEntity>,
        val selectedIds: Set<Long>,
        val destId: Long?,
        val startPoint: GeoPoint
    )

    private val routeInputsFlow = combine(
        tasks,
        places,
        selectedTaskIds,
        selectedDestinationId,
        routeStart
    ) { allTasks, allPlaces, selectedIds, destId, startPoint ->
        RouteInputs(allTasks, allPlaces, selectedIds, destId, startPoint)
    }

    // 路线页面停留期间更新迟到与闭馆预警，无需重新请求网络。
    private val routeClock = kotlinx.coroutines.flow.flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            kotlinx.coroutines.delay(60_000L - now % 60_000L)
        }
    }

    val routePlan: StateFlow<RoutePlanResult> = combine(
        routeInputsFlow,
        _walkMatrix,
        routeClock
    ) { inputs, walkMatrix, _ ->
        val placeMap = inputs.allPlaces.associateBy { it.id }
        val chosen = inputs.allTasks.filter { !it.isCompleted && it.id in inputs.selectedIds }
        val destination = inputs.destId?.let { placeMap[it] }
        routeEngine.planRouteWithWalkMatrix(
            start = inputs.startPoint,
            selectedTasks = chosen,
            placeMap = placeMap,
            destination = destination,
            walkMatrix = walkMatrix
        )
    }.flowOn(Dispatchers.Default).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        RoutePlanResult(
            startPoint = demoStart,
            destination = null,
            stops = emptyList(),
            finalLegMeters = 0,
            finalLegMinutes = 0,
            totalDistanceMeters = 0,
            totalWalkMinutes = 0,
            directToDestMinutes = null,
            detourMinutes = null,
            isAllFeasible = true
        )
    )

    private val _privacyState = MutableStateFlow(PrivacyToggleState())
    val privacyState: StateFlow<PrivacyToggleState> = _privacyState.asStateFlow()

    // Phase 3B：持久化精细化 App 白名单、残缺通知引导卡、按机型×来源捕获统计
    val whitelistConfig: StateFlow<NotificationWhitelistConfig> = NotificationCaptureStore.config
    val incompleteNotifications: StateFlow<List<IncompleteNotificationCard>> = NotificationCaptureStore.incompleteCards
    val notificationMetrics: StateFlow<List<NotificationSourceMetrics>> = NotificationCaptureStore.sourceMetrics
    val notificationRelay = NotificationCloudSettings.endpoint

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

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
                        .filter { it.receivedAt >= cutoff && store.config.value.allowsCapture(it.packageName, it.conversationKey) }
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

    fun observeEditTarget(id: Long) = taskDao.observeTask(id)

    fun shareEditTargetDeleted() {
        _toastMessage.value = "事项已删除，编辑已关闭"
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
        if (clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket(allowCloud = authorized)
        viewModelScope.launch {
            try {
                importGate.run(ticket) {
                    imports.withLock {
                        shareImports.insert(ShareImportSession(id, source, text, encodedUris, System.currentTimeMillis()))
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
        if (clearingLocalData) return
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
            val share = shareImports.next() ?: return
            if (!shareProcessingAllowed || !importGate.isCurrent(ticket)) return
            val perShare = if (share.id == cloudSessionId) ticket else ticket.copy(permittedAtEntry = false)
            val deliver: suspend (List<ParsedProposalItem>) -> Unit = {
                ShareImports.finish(db, share.id, it) { shareProcessingAllowed && importGate.isCurrent(ticket) }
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
        _pendingProposals.value = (_pendingProposals.value + proposals.filter(config::allowsProposal)).distinctProposals()
    }

    fun enableNotificationRelay(onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    NotificationCloudSettings.enableManaged(getApplication())
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CloudRelayQuotaException) {
                    "云解析额度暂不可用，请稍后重试"
                } catch (_: Exception) {
                    "暂时无法开启云解析，请检查网络后重试"
                }
            }
            onResult(error)
        }
    }

    fun configureNotificationRelay(address: String, token: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    NotificationCloudSettings.configure(getApplication(), address, token)
                    null
                } catch (e: IllegalArgumentException) {
                    e.message ?: "请核对代理地址和访问令牌"
                } catch (_: Exception) {
                    "无法保存代理配置"
                }
            }
            onResult(error)
        }
    }

    fun disableNotificationRelay() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication(), retainCustom = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _toastMessage.value = "本次已关闭云解析，但无法保存关闭状态，请重试"
            }
        }
    }

    fun loadCampusDemo() {
        viewModelScope.launch {
            taskWrites.withLock {
                val selection = db.withTransaction {
                    if (placeDao.getAllPlaces().isNotEmpty()) return@withTransaction null
                    insertCampusDemo()
                }
                if (selection == null) {
                    _toastMessage.value = "已有校园地点，已保留当前数据"
                    return@withLock
                }
                val (taskIds, destinationId) = selection
                _selectedTaskIds.value = taskIds
                _selectedDestinationId.value = destinationId
                _toastMessage.value = "已加载厦大翔安校区演示数据"
                refreshWalkingRoadNetwork(silent = true)
            }
        }
    }

    private suspend fun insertCampusDemo(): Pair<Set<Long>, Long> {
        // 校园 POI 坐标从 WGS-84 转为高德地图所用的 GCJ-02。
        // https://www.openstreetmap.org/way/935741263
        val library = PlaceEntity(
            name = "德旺图书馆",
            aliases = "德旺,图书馆,还书",
            latitude = 24.605464,
            longitude = 118.311413
        )
        // https://www.openstreetmap.org/node/13457523158
        val kunluan = PlaceEntity(
            name = "坤銮楼",
            aliases = "国际中文教育学院,海外教育学院",
            latitude = 24.606106,
            longitude = 118.312765,
            isCommonDestination = true
        )
        // https://www.openstreetmap.org/way/935730238
        val imaging = PlaceEntity(
            name = "分子影像大楼",
            aliases = "分子影像楼",
            latitude = 24.607045,
            longitude = 118.306526
        )
        val libraryId = placeDao.insert(library)
        val kunluanId = placeDao.insert(kunluan)
        val imagingId = placeDao.insert(imaging)

        val returnBookId = taskDao.insert(
            TaskEntity(
                title = "归还借阅图书",
                detail = "演示待办",
                category = TaskCategory.LIFE,
                placeId = libraryId,
                placeKeyword = library.name
            )
        )
        val collectMaterialsId = taskDao.insert(
            TaskEntity(
                title = "取课程资料",
                detail = "演示待办",
                category = TaskCategory.STUDY,
                placeId = imagingId,
                placeKeyword = imaging.name
            )
        )
        return setOf(returnBookId, collectMaterialsId) to kunluanId
    }

    /**
     * 手动新建事项清单（默认不设闹钟，仅当用户通过滚轮主动选择 customRemindAtMillis 时注册定时提醒）
     */
    fun addManualTask(
        title: String,
        detail: String,
        category: TaskCategory,
        placeId: Long?,
        placeKeywordOverride: String? = null,
        deadlineHoursFromNow: Int? = null,
        customRemindAtMillis: Long? = null,
        onSaved: () -> Unit
    ) {
        if (title.isBlank() || !_savingManual.compareAndSet(false, true)) return
        viewModelScope.launch {
            var committed = false
            try {
                taskWrites.withLock {
                    val now = System.currentTimeMillis()
                    if (customRemindAtMillis != null && customRemindAtMillis <= now) {
                        _toastMessage.value = "闹钟时间已过，请重新选择或关闭闹钟"
                        return@withLock
                    }
                    val allPlaces = placeDao.getAllPlaces()
                    val selectedPlace = placeId?.let { id -> allPlaces.firstOrNull { it.id == id } }
                    val trimmedCustomPlace = placeKeywordOverride?.trim()?.takeIf { it.isNotEmpty() }
                    val matchedCustomPlace = if (selectedPlace == null && trimmedCustomPlace != null) {
                        TaskUpdateEngine.matchKnownPlace(trimmedCustomPlace, allPlaces)
                    } else {
                        null
                    }
                    val resolvedPlace = selectedPlace ?: matchedCustomPlace
                    val resolvedPlaceKeyword = resolvedPlace?.name ?: trimmedCustomPlace

                    val remindAt = customRemindAtMillis
                    val deadline = when {
                        deadlineHoursFromNow != null && deadlineHoursFromNow > 0 -> now + deadlineHoursFromNow * 3600_000L
                        else -> null
                    }
                    val reqCode = TaskUpdateEngine.nextAlarmRequestCode(0, title.hashCode().toLong(), 1, now)

                    val entity = TaskEntity(
                        title = title.trim(),
                        detail = detail.trim(),
                        category = category,
                        sourceType = SourceType.MANUAL,
                        sourceTimestampMillis = now,
                        deadlineMillis = deadline,
                        remindAtMillis = remindAt,
                        alarmRequestCode = reqCode,
                        placeId = resolvedPlace?.id,
                        placeKeyword = resolvedPlaceKeyword
                    )
                    db.insertTaskWithReminder(entity)
                    committed = true
                    addDialogOpen.value = false
                    if (remindAt != null) {
                        val synced = TaskReminderScheduler.reconcilePendingReminders(getApplication())
                        _toastMessage.value = if (synced) "已新建并设置闹钟（${formatTime(remindAt)}）"
                            else "已新建事项，闹钟待同步"
                    } else {
                        _toastMessage.value = "已加入事项清单（未设闹钟）"
                    }
                    onSaved()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _toastMessage.value = if (committed) "事项已保存，请核对提醒设置" else "保存失败，输入已保留，请重试"
            } finally {
                _savingManual.value = false
            }
        }
    }

    /**
     * 手动编辑事项（支持编辑/新建/关闭闹钟、只改教室保留原提醒并重挂、改到未建档楼清旧绑定）：
     * - newRemindAtMillis == null 表示关闭/不设闹钟，并彻底撤销旧闹钟；
     * - 仅改教室且保留闹钟时，按新 version 重挂仍在未来的闹钟。
     */
    fun editTask(
        task: TaskEntity,
        newTitle: String,
        newDetail: String,
        newPlaceKeyword: String?,
        explicitPlaceId: Long?,
        newRemindAtMillis: Long?,
        operationId: String,
        onConflict: (TaskEntity) -> Unit,
        onFinished: () -> Unit,
        onSaved: () -> Unit
    ) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    if (newRemindAtMillis != task.remindAtMillis &&
                        newRemindAtMillis != null && newRemindAtMillis <= System.currentTimeMillis()) {
                        _toastMessage.value = "闹钟已过期，请重新选择或关闭闹钟"
                        return@withLock
                    }
                    var conflict: TaskEntity? = null
                    val result = db.withTransaction {
                        if (receiptDao.get(operationId) != null) return@withTransaction null
                        val latest = taskDao.getById(task.id) ?: return@withTransaction null
                        if (latest != task) {
                            conflict = latest
                            return@withTransaction null
                        }
                        val allPlaces = placeDao.getAllPlaces()
                        if (explicitPlaceId != null && allPlaces.none { it.id == explicitPlaceId }) {
                            _toastMessage.value = "所选地点已删除，请重新选择"
                            return@withTransaction null
                        }
                        if (newPlaceKeyword != latest.placeKeyword && explicitPlaceId == null &&
                            TaskUpdateEngine.placeCandidates(newPlaceKeyword, allPlaces).size > 1) {
                            _toastMessage.value = "有多个同名地点，请选择具体地点"
                            return@withTransaction null
                        }
                        val update = TaskUpdateEngine.applyManualEdit(
                            old = latest,
                            newTitle = newTitle,
                            newDetail = newDetail,
                            newPlaceKeyword = newPlaceKeyword,
                            explicitPlaceId = explicitPlaceId,
                            newRemindAtMillis = newRemindAtMillis,
                            knownPlaces = allPlaces,
                            nowMillis = System.currentTimeMillis()
                        )
                        writeTaskRevision(latest, update, "手动编辑：${update.changeSummary}", "手动修改", operationId)
                        update
                    }
                    if (result == null) {
                        if (receiptDao.get(operationId) != null) onSaved()
                        else if (conflict != null) {
                            onConflict(requireNotNull(conflict))
                            _toastMessage.value = "已保留草稿，请核对最新版本后再保存"
                        } else if (taskDao.getById(task.id) == null) {
                            _toastMessage.value = "事项已删除，草稿尚未写入"
                        }
                        return@withLock
                    }
                    onSaved()
                    _toastMessage.value = "已更新至 v${result.updatedTask.version}" +
                        if (result.placeBindingCleared) "，新地点待选点" else ""
                    syncTaskReminder(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _toastMessage.value = "编辑事项时出错，请核对事项与提醒状态"
                } finally {
                    onFinished()
                }
            }
        }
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
     * 勾选完成/取消完成（完成后自动撤销对应闹钟）
     */
    fun toggleTaskCompleted(task: TaskEntity, onSaved: (TaskEntity) -> Unit = {}) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    val result = db.withTransaction {
                        val latest = taskDao.getById(task.id)
                        if (latest != task) return@withTransaction null
                        val change = TaskUpdateEngine.toggleCompletion(task, System.currentTimeMillis())
                        writeTaskRevision(task, change, change.changeSummary, "清单操作")
                        change
                    }
                    if (result == null) {
                        _toastMessage.value = "事项已有变化，请核对后再操作"
                        return@withLock
                    }
                    if (result.updatedTask.isCompleted) _selectedTaskIds.value -= task.id
                    onSaved(result.updatedTask)
                    syncTaskReminder(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "操作异常，请核对事项和提醒状态"
                }
            }
        }
    }

    fun deleteTask(task: TaskEntity) {
        viewModelScope.launch {
            taskWrites.withLock {
                val deleted = db.withTransaction {
                    val latest = taskDao.getById(task.id) ?: return@withTransaction null
                    if (latest != task) return@withTransaction null
                    taskDao.delete(latest)
                    db.recordReminderChange(latest, null)
                    latest
                }
                if (deleted == null) {
                    _toastMessage.value = "事项已变更或删除，请核对后重试"
                    return@withLock
                }
                reconcileTaskReminders()
                _selectedTaskIds.value = _selectedTaskIds.value - deleted.id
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
        if (clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket()
        viewModelScope.launch {
            importGate.run(ticket) {
                imports.withLock { parseIncomingText(rawText, sourceApp, messageTimestampMillis, ticket) }
            }
        }
    }

    private suspend fun parseImport(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?, activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>, referenceTimestampMillis: Long?, ticket: ImportCaptureGate.Ticket
    ): List<ParsedProposalItem> {
        val ctx = getApplication<GeoMindApplication>()
        currentCoroutineContext().ensureActive()
        val connection = if (importGate.allowsCloud(ticket)) NotificationCloudSettings.connection(ctx) else null
        val router = connection?.router ?: HybridTaskParseRouter(localParser)
        return router.parse(rawText, sourceApp, messageTimestampMillis, activeTasks, knownPlaces,
            referenceTimestampMillis = referenceTimestampMillis,
            allowCloud = importGate.permission(ticket) {
                connection != null && NotificationCloudSettings.isImportConnectionCurrent(ticket, connection)
            }).proposals
    }

    private suspend fun parseIncomingText(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?,
        ticket: ImportCaptureGate.Ticket,
        deliver: suspend (List<ParsedProposalItem>) -> Unit = { enqueueProposals(ticket, it) }
    ): Boolean {
        _isParsing.value = true
        _parsingStatusText.value = "端侧解析中…"
        try {
            val active = taskDao.getProposalTasks()
            val allPlaces = placeDao.getAllPlaces()
            val proposals = withContext(Dispatchers.Default) {
                localParser.pastedSegments(rawText, messageTimestampMillis).flatMap { segment ->
                    parseImport(segment.text, sourceApp, segment.sent, active, allPlaces, segment.reference, ticket)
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
        if (uris.isEmpty() || clearingLocalData) return
        val ticket = NotificationCloudSettings.importTicket()
        ocrImports.submit { importGate.run(ticket) { parseScreenshots(uris, sourcePrefix, ticket) } }
    }

    fun cancelScreenshotImport() {
        ocrImports.cancel()
        _toastMessage.value = "已取消截图识别"
    }

    private suspend fun parseScreenshots(
        uris: List<Uri>, sourcePrefix: String, ticket: ImportCaptureGate.Ticket,
        deliver: suspend (List<ParsedProposalItem>) -> Unit = { enqueueProposals(ticket, it) }
    ): Boolean {
        _isParsing.value = true
        val ctx = getApplication<GeoMindApplication>()
        try {
            val ocrSummary = withContext(Dispatchers.IO) {
                screenshotOcrEngine.recognizeBatch(ctx, uris) { cur, total ->
                    _parsingStatusText.value = "端侧离线识字中 ($cur/$total)..."
                }
            }

            val active = taskDao.getProposalTasks()
            val allPlaces = placeDao.getAllPlaces()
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
                        referenceTimestampMillis = segment.referenceTimestampMillis,
                        ticket = ticket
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

    fun selectCandidate(item: ParsedProposalItem, task: TaskEntity) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item) return
        val selected = localParser.selectCandidate(item, task, places.value)
        _pendingProposals.value = listOf(selected) + _pendingProposals.value.drop(1)
    }

    fun selectProposalDeadline(item: ParsedProposalItem, deadline: Long) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item || !item.canChooseDeadline) return
        _pendingProposals.value = listOf(item.withReviewedDeadline(deadline)) + _pendingProposals.value.drop(1)
    }

    fun createDeliveryFromProposal(item: ParsedProposalItem) {
        if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== item || !item.canCreateDelivery) return
        val creation = item.copy(action = ProposalAction.CREATE, candidates = emptyList(), changeSummary = null)
        _pendingProposals.value = listOf(creation) + _pendingProposals.value.drop(1)
    }

    fun confirmProposal(
        proposal: ParsedProposalItem,
        chosenRemindAtMillis: Long? = null,
        hasExplicitRemindChoice: Boolean = false,
        selectedPlaceId: Long? = null,
        onSaved: (Long?) -> Unit
    ) {
        viewModelScope.launch {
            if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== proposal) return@launch
            _isConfirming.value = true
            try {
                val saved = taskWrites.withLock {
                    if (_pendingProposals.value.firstOrNull() !== proposal) return@withLock null
                    saveProposal(proposal, chosenRemindAtMillis, hasExplicitRemindChoice, selectedPlaceId)
                }
                if (saved != null) onSaved(saved.remindAtMillis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "保存提议时出错，请核对事项与提醒状态"
            } finally {
                _isConfirming.value = false
            }
        }
    }

    private suspend fun saveProposal(
        proposal: ParsedProposalItem,
        chosenRemindAtMillis: Long?,
        hasExplicitRemindChoice: Boolean,
        selectedPlaceId: Long?
    ): TaskEntity? {
        var newTask: TaskEntity? = null
        var update: TaskUpdateResult? = null
        var replacement: ParsedProposalItem? = null
        var needsPlaceSelection = false
        if ((hasExplicitRemindChoice || proposal.action == ProposalAction.CREATE) &&
            chosenRemindAtMillis != null && chosenRemindAtMillis <= System.currentTimeMillis()) {
            _toastMessage.value = "闹钟已过期，请重新选择或关闭闹钟"
            return null
        }
        val message = db.withTransaction {
            if (proposal.sourceType == SourceType.NOTIFICATION && !canDecideNotification(proposal)) {
                return@withTransaction "通知待确认项已清理或通知使用权已关闭"
            }
            if (receiptDao.get(proposal.operationId) != null) {
                inbox.consume(proposal.operationId)
                if (proposal.importSessionId != null) shareImports.consume(proposal.operationId)
                return@withTransaction "该提议已经确认"
            }
            val allPlaces = placeDao.getAllPlaces()
            val candidates = TaskUpdateEngine.placeCandidates(proposal.patch.placeKeyword, allPlaces)
            val selectedPlace = candidates.firstOrNull { it.id == selectedPlaceId }
            if ((candidates.size > 1 || selectedPlaceId != null) && selectedPlace == null) {
                needsPlaceSelection = true
                return@withTransaction "地点已变化或有多个同名地点，请重新选择"
            }
            val now = System.currentTimeMillis()
            val text = when (proposal.action) {
                ProposalAction.CREATE -> {
                    val active = taskDao.getProposalTasks()
                    if (active.any { it.matchesImport(proposal) }) {
                        "该事项已存在，已保留原事项"
                    } else {
                        val checked = localParser.recheckCampusCreation(proposal, active, placeDao.getAllPlaces())
                        if (checked != null) {
                            replacement = checked
                            return@withTransaction "清单中已有对应事项，请核对提议"
                        }
                        newTask = insertProposedTask(proposal, chosenRemindAtMillis, now, selectedPlace ?: candidates.singleOrNull())
                        "已确认新建：${newTask?.title}"
                    }
                }
                ProposalAction.NEEDS_REVIEW -> "未修改事项，请按原文核对"
                ProposalAction.CANCEL, ProposalAction.UPDATE -> {
                    val latest = proposal.targetTask?.let { taskDao.getById(it.id) }
                    when {
                        latest == null || latest.isCompleted -> "目标事项已删除或完成，已移除此提议"
                        else -> {
                            val reviewed = TaskUpdateEngine.reviewProposal(proposal, latest)
                            if (reviewed !== proposal) {
                                replacement = reviewed
                                return@withTransaction if (reviewed.action == ProposalAction.STALE_SOURCE) {
                                    "消息早于已确认的安排"
                                } else {
                                    "事项已变化，请核对新的差异后再确认"
                                }
                            }
                            val result = TaskUpdateEngine.applyProposalUpdate(
                                old = latest,
                                proposal = proposal,
                                knownPlaces = allPlaces,
                                nowMillis = now,
                                overrideRemindAtMillis = chosenRemindAtMillis,
                                useOverrideRemindAt = hasExplicitRemindChoice,
                                selectedPlace = selectedPlace
                            )
                            writeTaskRevision(latest, result, proposal.evidenceQuote, proposal.sourceApp, proposal.operationId)
                            update = result
                            if (proposal.action == ProposalAction.CANCEL) "已取消事项和提醒" else "已更新至 v${result.updatedTask.version}"
                        }
                    }
                }
                ProposalAction.DUPLICATE -> "已保留原事项"
                ProposalAction.STALE_SOURCE -> "已拦截过时消息，保留已确认的安排"
                ProposalAction.IGNORE -> null
            }
            logDao.insert(
                CaptureLogEntity(
                    sourcePkg = proposal.notificationPackage ?: proposal.sourceType.name,
                    maskedSnippet = "",
                    routeLayer = proposal.routeLayer,
                    userAction = UserFeedbackAction.ACCEPTED
                )
            )
            if (update == null) {
                receiptDao.insert(TaskWriteReceipt(proposal.operationId, newTask?.id, newTask?.version))
            }
            if (proposal.sourceType == SourceType.NOTIFICATION) {
                check(canDecideNotification(proposal))
                inbox.consume(proposal.operationId)
            }
            if (proposal.importSessionId != null) check(shareImports.consume(proposal.operationId) == 1)
            logDao.prune(now - NotificationInbox.RETENTION_MS)
            text
        }

        if (needsPlaceSelection) {
            _toastMessage.value = message
            return null
        }
        // 先消费已提交的提议，避免调度出错后重试时重复写入。
        _pendingProposals.value = _pendingProposals.value.flatMap {
            if (it === proposal) listOfNotNull(replacement) else listOf(it)
        }
        _toastMessage.value = message
        update?.let { syncTaskReminder(it) }
        if (newTask?.remindAtMillis != null) reconcileTaskReminders()
        return update?.updatedTask ?: newTask
    }

    private suspend fun insertProposedTask(
        proposal: ParsedProposalItem, chosenRemindAtMillis: Long?, now: Long, place: PlaceEntity?
    ): TaskEntity {
        val task = TaskEntity(
            title = proposal.patch.title ?: "未命名事务",
            detail = TaskUpdateEngine.mergeDetail("", proposal.patch.detailReplace, proposal.patch.detailAppend),
            category = proposal.patch.category ?: TaskCategory.LIFE,
            sourceType = proposal.sourceType,
            sourceApp = proposal.sourceApp,
            sourceQuote = proposal.evidenceQuote,
            sourceTimestampMillis = proposal.sourceTimestampMillis ?: TaskEntity.UNKNOWN_SOURCE_TIMESTAMP,
            deadlineMillis = proposal.patch.deadlineMillis,
            remindAtMillis = chosenRemindAtMillis?.takeIf { it > now },
            alarmRequestCode = TaskUpdateEngine.nextAlarmRequestCode(0, proposal.evidenceQuote.hashCode().toLong(), 1, now),
            placeId = place?.id,
            placeKeyword = place?.name ?: proposal.patch.placeKeyword
        )
        return task.copy(id = db.insertTaskWithReminder(task))
    }

    private suspend fun writeTaskRevision(
        old: TaskEntity, result: TaskUpdateResult, evidence: String, source: String,
        operationId: String = UUID.randomUUID().toString()
    ) {
        val updated = result.updatedTask
        db.saveTaskWithRevision(
            TaskWrite(old.id, old.version, operationId),
            updated,
            TaskRevisionEntity(
                taskId = updated.id,
                version = updated.version,
                changeSummary = result.changeSummary,
                oldSnapshotJson = revisionSnapshot(old),
                newSnapshotJson = revisionSnapshot(updated),
                evidenceQuote = evidence,
                sourceApp = source
            )
        )
    }

    private fun revisionSnapshot(task: TaskEntity): String =
        "标题:${task.title} | 地点:${task.placeKeyword ?: "-"} | 时间:${formatTime(task.deadlineMillis)} | 提醒:${formatTime(task.remindAtMillis)} | 要求:${task.detail}"

    private suspend fun syncTaskReminder(result: TaskUpdateResult) {
        reconcileTaskReminders()
        val id = result.updatedTask.id
        if (id in _selectedTaskIds.value) {
            if (result.placeBindingCleared || result.updatedTask.isCompleted) _selectedTaskIds.value -= id
            refreshWalkingRoadNetwork(silent = true)
        }
    }

    private suspend fun reconcileTaskReminders() {
        if (!TaskReminderScheduler.reconcilePendingReminders(getApplication())) {
            _toastMessage.value = "事项变更已保存，闹钟待同步"
        }
    }

    private suspend fun canDecideNotification(proposal: ParsedProposalItem): Boolean =
        NotificationCaptureStore.hasSystemAccess.value &&
            NotificationCaptureStore.config.value.allowsProposal(proposal) &&
            inbox.containsPending(proposal.operationId)

    fun dismissProposal(proposal: ParsedProposalItem) {
        viewModelScope.launch {
            taskWrites.withLock {
                if (_isConfirming.value || _pendingProposals.value.firstOrNull() !== proposal) return@withLock
                db.withTransaction {
                    if (proposal.sourceType == SourceType.NOTIFICATION) {
                        if (!canDecideNotification(proposal)) return@withTransaction
                        inbox.consume(proposal.operationId)
                    }
                    if (proposal.importSessionId != null) shareImports.consume(proposal.operationId)
                    logDao.insert(CaptureLogEntity(
                        sourcePkg = proposal.notificationPackage ?: proposal.sourceType.name,
                        maskedSnippet = "",
                        routeLayer = proposal.routeLayer,
                        userAction = UserFeedbackAction.IGNORED
                    ))
                    logDao.prune(System.currentTimeMillis() - NotificationInbox.RETENTION_MS)
                }
                _pendingProposals.value = _pendingProposals.value.filterNot { it === proposal }
            }
        }
    }

    fun toggleSelectTaskForRoute(taskId: Long) {
        val current = _selectedTaskIds.value
        _selectedTaskIds.value = if (taskId in current) current - taskId else current + taskId
        refreshWalkingRoadNetwork(silent = true)
    }

    fun selectDestination(placeId: Long?) {
        _selectedDestinationId.value = placeId
        refreshWalkingRoadNetwork(silent = true)
    }

    private fun walkingRouteInputs() = WalkingRouteInputs(
        routeStart.value, _selectedTaskIds.value, _selectedDestinationId.value
    )

    /**
     * Phase 3A：调用高德步行路径规划刷新真实校园步行路网（绕行围墙/校门），失败时自动降级为离线估算
     */
    fun refreshWalkingRoadNetwork(silent: Boolean = false) {
        if (!amapAccess.initializeIfConsented()) {
            _routeNotice.value = null
            if (!silent) _toastMessage.value = amapStatus.value.message
            return
        }
        val requestRevision = amapAccess.beginRouteRequest() ?: return
        val request = walkingRouteRequest(walkingRouteInputs(), _currentLocation.value, silent)
        routeStart.value = request.inputs.start
        roadNetworkRefresh?.cancel()
        roadNetworkRefresh = viewModelScope.launch {
            _isRefreshingRoute.value = true
            _routeNotice.value = null
            try {
                val allPlaces = placeDao.getAllPlaces()
                val placeMap = allPlaces.associateBy { it.id }
                val (start, selectedIds, destId) = request.inputs
                val tasksToVisit = taskDao.getActiveTasks()
                    .filter { it.id in selectedIds && it.placeId in placeMap }
                val dest = destId?.let { placeMap[it] }

                val authorized = amapAccess.acceptsRouteResult(requestRevision)
                if (!request.acceptsResult(walkingRouteInputs(), isActive, authorized)) return@launch
                if (tasksToVisit.isEmpty() && dest == null) {
                    _walkMatrix.value = emptyMap()
                    _routeNotice.value = "先选一个「下一站」或勾选已绑定地点的待办，再重算步行路线"
                    return@launch
                }

                val previousLegs = _walkMatrix.value
                val planned = withContext(Dispatchers.Default) {
                    routeEngine.planRouteWithWalkMatrix(start, tasksToVisit, placeMap, dest, previousLegs)
                }

                val readyToFetch = amapAccess.acceptsRouteResult(requestRevision)
                if (!request.acceptsResult(walkingRouteInputs(), isActive, readyToFetch)) return@launch
                val fetched = amapRouteService.fetchWalkMatrixForPlan(
                    context = getApplication(),
                    start = start,
                    stopPlaces = planned.stops.map { it.place },
                    destination = dest,
                    forceRefresh = request.forceRefresh
                )
                val stillAuthorized = amapAccess.acceptsRouteResult(requestRevision)
                if (!request.acceptsResult(walkingRouteInputs(), isActive, stillAuthorized)) return@launch
                _walkMatrix.value = fetched.legs
                val reason = fetched.failureHint()
                if (reason != null) {
                    android.util.Log.w("GeoMindRoute", "route_query codes=${fetched.errorCodes.sorted()}")
                }
                _routeNotice.value = when {
                    fetched.requestedLegs == 0 -> "路线点坐标相同，无需步行"
                    reason != null && fetched.legs.isEmpty() -> "$reason，已显示直线估算"
                    reason != null && fetched.legs.size < fetched.requestedLegs ->
                        "$reason，缺失的路段使用直线估算"
                    reason != null -> "$reason，保留上次可用的路线"
                    !silent -> "已更新步行路线"
                    else -> null
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                val authorized = amapAccess.acceptsRouteResult(requestRevision)
                if (request.acceptsResult(walkingRouteInputs(), isActive, authorized)) {
                    android.util.Log.w("GeoMindRoute", "route_query error=${t.javaClass.simpleName}")
                    _routeNotice.value = "路线查询异常，请重试。地图会保留可用路线并估算缺失路段"
                }
            } finally {
                if (isActive) _isRefreshingRoute.value = false
            }
        }
    }

    fun setAmapConsent(allowed: Boolean) {
        roadNetworkRefresh?.cancel()
        locationRefresh?.cancel()
        _isRefreshingRoute.value = false
        _isLocating.value = false
        _routeNotice.value = null
        _walkMatrix.value = emptyMap()
        _currentLocation.value = demoStart
        routeStart.value = demoStart
        hasGpsFix = false
        amapRouteService.clearCache()
        if (allowed) {
            amapAccess.approve()
            refreshWalkingRoadNetwork(silent = true)
        } else {
            amapAccess.revoke()
        }
    }

    /**
     * Phase 3A：调用高德北斗/GNSS 融合定位获取当前真实校园坐标（含系统原生 GNSS 自动兜底），并重算路线
     */
    fun refreshCurrentGpsLocation() {
        locationRefresh?.cancel()
        val consentRevision = amapAccess.revision
        locationRefresh = viewModelScope.launch {
            _isLocating.value = true
            try {
                val res = amapRouteService.fetchCurrentLocation(getApplication())
                if (!isActive || consentRevision != amapAccess.revision) return@launch
                res.onSuccess(::applyGpsFix).onFailure { err ->
                    android.util.Log.w("GeoMindLocation", "location_callback error=${err.javaClass.simpleName}")
                    _toastMessage.value = err.message ?: "定位失败，可先使用下方模拟位置"
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                if (consentRevision == amapAccess.revision) {
                    android.util.Log.w("GeoMindLocation", "location_request error=${t.javaClass.simpleName}")
                    _toastMessage.value = "定位异常(${t.javaClass.simpleName})：${t.message ?: "已保留当前位置"}"
                }
            } finally {
                if (isActive) _isLocating.value = false
            }
        }
    }

    private fun applyGpsFix(point: GeoPoint) {
        val previous = _currentLocation.value.takeIf { hasGpsFix }
        val update = classifyLocationUpdate(previous, routeStart.value, point)
        if (update == LocationUpdate.IGNORE) {
            _toastMessage.value = "定位位置无明显变化"
            return
        }
        hasGpsFix = true
        _currentLocation.value = point
        _toastMessage.value = "已更新当前定位：${point.name}"
        if (update == LocationUpdate.REPLAN) {
            routeStart.value = point
            refreshWalkingRoadNetwork(silent = true)
        }
    }

    /**
     * Phase 3A：在高德底图选点建档，并立即绑定待办（解决「新地点待选点」并触发路线重算）
     */
    fun savePickedPlaceAndBindTask(
        targetTask: TaskEntity?,
        placeName: String,
        latitude: Double,
        longitude: Double,
        closeHour: Int?,
        isCommonDestination: Boolean,
        operationId: String,
        onConflict: (TaskEntity) -> Unit,
        onSaved: () -> Unit,
        onFinished: () -> Unit,
        selectAsDestination: Boolean = false
    ) {
        val trimmed = placeName.trim()
        if (trimmed.isEmpty() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            onFinished()
            return
        }
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    var conflict: TaskEntity? = null
                    val saved = db.withTransaction {
                        if (receiptDao.get(operationId) != null) return@withTransaction null
                        val current = if (targetTask != null) {
                            val task = taskDao.getById(targetTask.id)
                            if (task == null || task.isCompleted) return@withTransaction null
                            if (task != targetTask) {
                                conflict = task
                                return@withTransaction null
                            }
                            task
                        } else null
                        val place = PlaceEntity(
                            name = trimmed,
                            aliases = trimmed,
                            latitude = latitude,
                            longitude = longitude,
                            radiusMeters = 100f,
                            closeHour = closeHour,
                            isCommonDestination = isCommonDestination
                        )
                        val savedPlace = place.copy(id = placeDao.insert(place))
                        val updated = if (current == null) {
                            receiptDao.insert(TaskWriteReceipt(operationId, null, null))
                            null
                        } else {
                            val update = TaskUpdateEngine.applyManualEdit(
                                old = current,
                                explicitPlaceId = savedPlace.id,
                                knownPlaces = listOf(savedPlace),
                                nowMillis = System.currentTimeMillis()
                            )
                            writeTaskRevision(current, update, "地图选点：$trimmed", "手动修改", operationId)
                            update
                        }
                        savedPlace.id to updated
                    }
                    if (receiptDao.get(operationId) == null) {
                        conflict?.let(onConflict)
                        _toastMessage.value = if (conflict == null) "目标事项已删除或完成"
                            else "事项已更新，已保留选点，请核对后再次保存"
                        return@withLock
                    }
                    if (selectAsDestination && saved != null) {
                        _selectedDestinationId.value = saved.first
                    }
                    onSaved()
                    saved?.second?.let {
                        syncTaskReminder(it)
                        _selectedTaskIds.value = _selectedTaskIds.value + it.updatedTask.id
                    }
                    _toastMessage.value = "已保存校园地点：$trimmed"
                    refreshWalkingRoadNetwork(silent = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "保存选点时出错，请核对地点和提醒状态"
                } finally {
                    onFinished()
                }
            }
        }
    }

    fun deleteSavedPlace(place: PlaceEntity) {
        viewModelScope.launch {
            taskWrites.withLock {
                try {
                    val unboundIds = db.withTransaction {
                        val boundTasks = taskDao.getTasksAtPlace(place.id)
                        val now = System.currentTimeMillis()
                        for (task in boundTasks) {
                            val change = TaskUpdateEngine.applyManualEdit(
                                old = task,
                                newPlaceKeyword = null,
                                knownPlaces = emptyList(),
                                nowMillis = now
                            )
                            val unbound = change.copy(
                                updatedTask = change.updatedTask.copy(
                                    detail = task.detail,
                                    placeKeyword = task.placeKeyword?.takeIf { it.isNotBlank() } ?: place.name
                                ),
                                changeSummary = "删除地点，解除地点绑定"
                            )
                            writeTaskRevision(task, unbound, unbound.changeSummary, "管理地点")
                        }
                        placeDao.delete(place)
                        boundTasks.map { it.id }.toSet()
                    }
                    if (_selectedDestinationId.value == place.id) _selectedDestinationId.value = null
                    _selectedTaskIds.value -= unboundIds
                    refreshWalkingRoadNetwork(silent = true)
                    _toastMessage.value = "已删除「${place.name}」"
                    if (unboundIds.isNotEmpty()) reconcileTaskReminders()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _toastMessage.value = "管理地点时出错，请核对地点和提醒状态"
                }
            }
        }
    }

    fun updateSavedPlaceCoordinates(place: PlaceEntity, latitude: Double, longitude: Double) {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        viewModelScope.launch {
            if (placeDao.updateCoordinates(place.id, latitude, longitude) == 0) {
                _toastMessage.value = "此地点已删除"
                return@launch
            }
            _toastMessage.value = "已校正「${place.name}」的坐标"
            refreshWalkingRoadNetwork(silent = true)
        }
    }

    /**
     * 演示/验收辅助：模拟走到某个校园地点 100m 围栏内，真实触发系统顺路合并通知卡
     */
    fun simulateArriveAtPlace(place: PlaceEntity) {
        locationRefresh?.cancel()
        _isLocating.value = false
        val start = GeoPoint("模拟起点 · ${place.name}附近", place.latitude, place.longitude)
        _currentLocation.value = start
        routeStart.value = start
        hasGpsFix = false
        refreshWalkingRoadNetwork(silent = true)
        val tasksAtPlace = tasks.value.filter { !it.isCompleted && it.placeId == place.id }
        if (tasksAtPlace.isEmpty()) {
            _toastMessage.value = "已移动到 ${place.name} 附近，当前该点无未完成待办"
        } else {
            TaskReminderScheduler.sendDetourBundleNotification(
                context = getApplication(),
                placeName = place.name,
                tasksAtPlace = tasksAtPlace,
                detourMinutes = routePlan.value.detourMinutes
            )
            _toastMessage.value = "已触发顺路围栏通知：${place.name}（${tasksAtPlace.size} 项待办）"
        }
    }

    fun updatePrivacy(transform: (PrivacyToggleState) -> PrivacyToggleState) {
        _privacyState.value = transform(_privacyState.value)
    }

    fun updateWhitelistConfig(transform: (NotificationWhitelistConfig) -> NotificationWhitelistConfig) {
        NotificationCaptureStore.updateConfig(getApplication(), transform)
        val updated = NotificationCaptureStore.config.value
        _pendingProposals.value = _pendingProposals.value.filter(updated::allowsProposal)
        viewModelScope.launch {
            taskWrites.withLock {
                NotificationCaptureStore.pruneInbox(getApplication(), NotificationCaptureStore.hasSystemAccess.value, updated)
            }
        }
    }

    fun dismissIncompleteNotification(id: Long) {
        NotificationCaptureStore.dismissIncompleteCard(id)
    }

    val reminderTraces = db.reminderTraceDao().observe()

    fun clearReminderTraces() = com.geomind.app.service.AlarmJournal.clear(getApplication())

    fun clearAudit() {
        viewModelScope.launch { taskWrites.withLock { logDao.clearAll() } }
    }

    fun clearNotificationMetrics() {
        NotificationCaptureStore.clearMetrics()
        _toastMessage.value = "已清空通知捕获实测统计"
    }

    fun clearAllLocalData() {
        if (clearingLocalData) return
        clearingLocalData = true
        NotificationCaptureStore.setClearing(true)
        importGate.invalidate()
        ocrImports.cancel()
        viewModelScope.launch {
            try {
                imports.withLock {
                    taskWrites.withLock {
                        db.withTransaction {
                            NotificationCaptureStore.clearLocalSettings(getApplication())
                            inbox.clear()
                            shareImports.clear()
                            taskDao.getActiveTasks().forEach { db.recordReminderChange(it, null) }
                            taskDao.clearAll()
                            placeDao.clearAll()
                            revisionDao.clearAll()
                            db.openHelper.writableDatabase.execSQL("DELETE FROM legacy_task_revisions")
                            logDao.clearAll()
                            receiptDao.clearAll()
                        }
                        _pendingProposals.value = emptyList()
                        _selectedTaskIds.value = emptySet()
                        _selectedDestinationId.value = null
                        reconcileTaskReminders()
                        clearReminderTraces()
                        withContext(Dispatchers.IO) { NotificationCloudSettings.disable(getApplication()) }
                        _toastMessage.value = "已清空本机事项、地点、待核对提议、历史记录与诊断日志"
                    }
                }
            } finally {
                NotificationCaptureStore.setClearing(false)
                clearingLocalData = false
            }
        }
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun formatTime(millis: Long?): String {
        if (millis == null) return "待核对"
        return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))
    }
}
