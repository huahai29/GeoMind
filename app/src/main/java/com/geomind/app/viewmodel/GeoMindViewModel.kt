package com.geomind.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.BuildConfig
import com.geomind.app.GeoMindApplication
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.data.entity.UserFeedbackAction
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PrivacyMasker
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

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

    private val masker = PrivacyMasker()
    private val localParser = LocalTaskParser(masker)
    private val deepSeekConfig = DeepSeekConfig(
        apiKey = BuildConfig.DEEPSEEK_API_KEY,
        model = BuildConfig.DEEPSEEK_MODEL
    )
    private val hybridRouter = HybridTaskParseRouter(
        localParser = localParser,
        l2Parser = if (deepSeekConfig.isConfigured) DeepSeekL2Parser(deepSeekConfig, masker) else null
    )
    private val routeEngine = RouteDetourEngine()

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

    // 自选待办路线规划状态
    private val _selectedTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedTaskIds: StateFlow<Set<Long>> = _selectedTaskIds.asStateFlow()

    private val _selectedDestinationId = MutableStateFlow<Long?>(null)
    val selectedDestinationId: StateFlow<Long?> = _selectedDestinationId.asStateFlow()

    // 当前模拟/真实起点（默认设为“三教204”，Phase 3 接入高德北斗/GNSS 实时定位）
    private val _currentLocation = MutableStateFlow(
        GeoPoint("当前位置 · 三教附近", 34.2452, 108.9125)
    )
    val currentLocation: StateFlow<GeoPoint> = _currentLocation.asStateFlow()

    // 实时计算的顺路路线结果
    val routePlan: StateFlow<RoutePlanResult> = combine(
        tasks,
        places,
        selectedTaskIds,
        selectedDestinationId,
        currentLocation
    ) { allTasks, allPlaces, selectedIds, destId, startPoint ->
        val placeMap = allPlaces.associateBy { it.id }
        val chosen = allTasks.filter { !it.isCompleted && it.id in selectedIds }
        val destination = destId?.let { placeMap[it] }
        routeEngine.planRoute(
            start = startPoint,
            selectedTasks = chosen,
            placeMap = placeMap,
            destination = destination
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        RoutePlanResult(
            startPoint = GeoPoint("三教附近", 34.2452, 108.9125),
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

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _isParsing = MutableStateFlow(false)
    val isParsing: StateFlow<Boolean> = _isParsing.asStateFlow()

    init {
        seedCampusDemoDataIfNeeded()
    }

    private fun seedCampusDemoDataIfNeeded() {
        viewModelScope.launch {
            if (placeDao.getAllPlaces().isNotEmpty()) return@launch

            val defaultPlaces = listOf(
                PlaceEntity(name = "东区菜鸟驿站", aliases = "菜鸟,驿站,快递点", latitude = 34.2466, longitude = 108.9148, radiusMeters = 100f, closeHour = 21, isCommonDestination = false),
                PlaceEntity(name = "图书馆", aliases = "图馆,借书,还书", latitude = 34.2474, longitude = 108.9112, radiusMeters = 120f, closeHour = 22, isCommonDestination = false),
                PlaceEntity(name = "打印店", aliases = "图文,打印,复印", latitude = 34.2459, longitude = 108.9136, radiusMeters = 80f, closeHour = 21, isCommonDestination = false),
                PlaceEntity(name = "三教204", aliases = "三教,教学楼", latitude = 34.2452, longitude = 108.9125, radiusMeters = 100f, closeHour = 22, isCommonDestination = true),
                PlaceEntity(name = "实验楼B301", aliases = "实验楼,物理实验楼,B301", latitude = 34.2439, longitude = 108.9154, radiusMeters = 100f, closeHour = 22, isCommonDestination = true),
                PlaceEntity(name = "南区操场", aliases = "操场,体育场", latitude = 34.2428, longitude = 108.9118, radiusMeters = 120f, closeHour = 22, isCommonDestination = false),
                PlaceEntity(name = "南区宿舍", aliases = "宿舍,寝室,回寝", latitude = 34.2485, longitude = 108.9162, radiusMeters = 120f, closeHour = null, isCommonDestination = true)
            )
            placeDao.insertAll(defaultPlaces)
            val savedPlaces = placeDao.getAllPlaces().associateBy { it.name }

            val now = System.currentTimeMillis()
            val tomorrow10am = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 10)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
            }.timeInMillis

            val t1Id = taskDao.insert(
                TaskEntity(
                    title = "大物实验课",
                    detail = "需携带纸质预习报告",
                    category = TaskCategory.CLASS_VENUE,
                    sourceType = SourceType.SHARE_OCR,
                    sourceApp = "学习通截屏",
                    sourceQuote = "周六上午10:00三教204上大物实验课，带纸质预习报告",
                    sourceTimestampMillis = now - 3600_000L * 4,
                    deadlineMillis = tomorrow10am,
                    remindAtMillis = tomorrow10am - 3600_000L,
                    alarmRequestCode = 10001,
                    placeId = savedPlaces["三教204"]?.id,
                    placeKeyword = "三教204"
                )
            )
            val t2Id = taskDao.insert(
                TaskEntity(
                    title = "东区菜鸟驿站取快递",
                    detail = "取件码：3-2-104",
                    category = TaskCategory.DELIVERY,
                    sourceType = SourceType.NOTIFICATION,
                    sourceApp = "短信 · 菜鸟驿站",
                    sourceQuote = "【菜鸟驿站】您的包裹已到东区菜鸟驿站，凭取件码 3-2-104 领取",
                    sourceTimestampMillis = now - 3600_000L * 2,
                    placeId = savedPlaces["东区菜鸟驿站"]?.id,
                    placeKeyword = "东区菜鸟驿站"
                )
            )
            val t3Id = taskDao.insert(
                TaskEntity(
                    title = "打印实验预习报告",
                    detail = "双面打印 4 页",
                    category = TaskCategory.STUDY,
                    sourceType = SourceType.MANUAL,
                    placeId = savedPlaces["打印店"]?.id,
                    placeKeyword = "打印店"
                )
            )
            val t4Id = taskDao.insert(
                TaskEntity(
                    title = "归还图书馆《算法导论》",
                    detail = "明晚前到期，避免产生逾期费",
                    category = TaskCategory.LIFE,
                    sourceType = SourceType.NOTIFICATION,
                    sourceApp = "图书馆服务通知",
                    deadlineMillis = now + 26L * 3600_000L,
                    remindAtMillis = now + 20L * 3600_000L,
                    alarmRequestCode = 10004,
                    placeId = savedPlaces["图书馆"]?.id,
                    placeKeyword = "图书馆"
                )
            )

            // 默认勾选 3 个常用顺路待办 + 下一站设为“南区宿舍”
            _selectedTaskIds.value = setOf(t2Id, t3Id, t4Id)
            _selectedDestinationId.value = savedPlaces["南区宿舍"]?.id
            // 确保第一条非空引用
            if (t1Id > 0) {
                taskDao.getById(t1Id)?.let {
                    TaskReminderScheduler.scheduleReminder(getApplication(), it)
                }
            }
        }
    }

    /**
     * 手动新建事项清单 + 注册定时防漏提醒（支持分钟级定时，便于 Phase 1 真机锁屏实测）
     */
    fun addManualTask(
        title: String,
        detail: String,
        category: TaskCategory,
        placeId: Long?,
        placeKeywordOverride: String? = null,
        deadlineHoursFromNow: Int? = null,
        remindMinutesFromNow: Int? = null
    ) {
        if (title.isBlank()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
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

            val remindAt = when {
                remindMinutesFromNow != null && remindMinutesFromNow > 0 -> now + remindMinutesFromNow * 60_000L
                deadlineHoursFromNow != null && deadlineHoursFromNow > 0 ->
                    TaskUpdateEngine.computeDefaultRemindAt(now + deadlineHoursFromNow * 3600_000L, now)
                else -> null
            }
            val deadline = when {
                deadlineHoursFromNow != null && deadlineHoursFromNow > 0 -> now + deadlineHoursFromNow * 3600_000L
                remindAt != null -> remindAt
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
            val id = taskDao.insert(entity)
            TaskReminderScheduler.scheduleReminder(getApplication(), entity.copy(id = id))
            _toastMessage.value = when {
                remindAt != null -> "已新建并设定时提醒（${formatTime(remindAt)}）"
                else -> "已加入事项清单"
            }
        }
    }

    /**
     * 手动编辑事项（改期 / 只改教室 / 改到未建档楼）：
     * - 仅改教室时保留原 remindAtMillis，但因 version+1 必须撤销旧闹钟并按新 version 重挂；
     * - 改到未建档楼时自动清除旧 placeId 并移出当前顺路路线。
     */
    fun editTask(
        task: TaskEntity,
        newTitle: String,
        newDetail: String,
        newPlaceKeyword: String?,
        explicitPlaceId: Long?,
        keepOriginalReminder: Boolean,
        remindMinutesFromNow: Int?
    ) {
        viewModelScope.launch {
            val ctx = getApplication<GeoMindApplication>()
            val now = System.currentTimeMillis()
            val allPlaces = placeDao.getAllPlaces()

            val targetRemindAt = if (keepOriginalReminder) {
                task.remindAtMillis
            } else {
                remindMinutesFromNow?.takeIf { it > 0 }?.let { now + it * 60_000L }
            }
            val targetDeadline = if (keepOriginalReminder) {
                task.deadlineMillis
            } else {
                targetRemindAt
            }

            val result = TaskUpdateEngine.applyManualEdit(
                old = task,
                newTitle = newTitle,
                newDetail = newDetail,
                newPlaceKeyword = newPlaceKeyword,
                explicitPlaceId = explicitPlaceId,
                newDeadlineMillis = targetDeadline,
                newRemindAtMillis = targetRemindAt,
                knownPlaces = allPlaces,
                nowMillis = now
            )

            if (result.shouldCancelOldAlarm) {
                TaskReminderScheduler.cancelReminder(ctx, result.oldAlarmRequestCode)
            }
            taskDao.update(result.updatedTask)
            if (result.shouldScheduleNewAlarm) {
                TaskReminderScheduler.scheduleReminder(ctx, result.updatedTask)
            }
            if (result.placeBindingCleared) {
                _selectedTaskIds.value = _selectedTaskIds.value - result.updatedTask.id
            }

            revisionDao.insert(
                TaskRevisionEntity(
                    taskId = result.updatedTask.id,
                    version = result.updatedTask.version,
                    changeSummary = result.changeSummary,
                    oldSnapshotJson = "地点:${task.placeKeyword ?: "-"} | 提醒:${formatTime(task.remindAtMillis)} | 要求:${task.detail}",
                    newSnapshotJson = "地点:${result.updatedTask.placeKeyword ?: "-"} | 提醒:${formatTime(result.updatedTask.remindAtMillis)} | 要求:${result.updatedTask.detail}",
                    evidenceQuote = "手动编辑：${result.changeSummary}",
                    sourceApp = "手动修改"
                )
            )

            _toastMessage.value = buildString {
                append("已更新至 v${result.updatedTask.version}")
                if (result.shouldScheduleNewAlarm) {
                    append("（闹钟已按新版本重挂：${formatTime(result.updatedTask.remindAtMillis)}）")
                } else {
                    append("（旧闹钟已撤销）")
                }
                if (result.placeBindingCleared) {
                    append(" · 新地点待选点，已从当前路线移除旧坐标")
                }
            }
        }
    }

    fun rescheduleAllRemindersNow() {
        viewModelScope.launch {
            TaskReminderScheduler.rescheduleAllActiveReminders(getApplication())
        }
    }

    /**
     * 勾选完成/取消完成（完成后自动撤销对应闹钟）
     */
    fun toggleTaskCompleted(task: TaskEntity) {
        viewModelScope.launch {
            val updated = task.copy(
                isCompleted = !task.isCompleted,
                updatedAtMillis = System.currentTimeMillis()
            )
            taskDao.update(updated)
            if (updated.isCompleted) {
                TaskReminderScheduler.cancelReminder(getApplication(), updated.alarmRequestCode)
                _selectedTaskIds.value = _selectedTaskIds.value - updated.id
            } else {
                TaskReminderScheduler.scheduleReminder(getApplication(), updated)
            }
        }
    }

    fun deleteTask(task: TaskEntity) {
        viewModelScope.launch {
            TaskReminderScheduler.cancelReminder(getApplication(), task.alarmRequestCode)
            taskDao.delete(task)
            _selectedTaskIds.value = _selectedTaskIds.value - task.id
        }
    }

    /**
     * 解析导入的文本或截屏（支持 L1 本地正则 + 全请求脱敏 L2 DeepSeek 自动分层路由与降级）
     */
    fun analyzeIncomingText(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long? = System.currentTimeMillis()
    ) {
        viewModelScope.launch {
            _isParsing.value = true
            try {
                val active = taskDao.getActiveTasks()
                val allPlaces = placeDao.getAllPlaces()
                val result = withContext(Dispatchers.IO) {
                    hybridRouter.parse(
                        rawText = rawText,
                        sourceApp = sourceApp,
                        messageTimestampMillis = messageTimestampMillis,
                        activeTasks = active,
                        knownPlaces = allPlaces
                    )
                }
                if (result.proposals.isEmpty()) {
                    _toastMessage.value = result.fallbackReason
                        ?: "未识别到可执行的日程或变更事项（已过滤闲聊）"
                } else {
                    _pendingProposals.value = result.proposals
                    if (result.fallbackReason != null) {
                        _toastMessage.value = "L2 暂不可用，已自动降级为 L1 本地解析"
                    }
                }
            } finally {
                _isParsing.value = false
            }
        }
    }

    /**
     * 用户确认某条解析提议（核心：增量 Patch 应用 + 变更历史归档 + 自动撤销旧闹钟）
     */
    fun confirmProposal(proposal: ParsedProposalItem) {
        viewModelScope.launch {
            val ctx = getApplication<GeoMindApplication>()
            val allPlaces = placeDao.getAllPlaces()
            val matchedPlace = TaskUpdateEngine.matchKnownPlace(proposal.patch.placeKeyword, allPlaces)

            when (proposal.action) {
                ProposalAction.CREATE -> {
                    val now = System.currentTimeMillis()
                    val deadline = proposal.patch.deadlineMillis
                    val remindAt = TaskUpdateEngine.computeDefaultRemindAt(deadline, now)
                    val newTask = TaskEntity(
                        title = proposal.patch.title ?: "未命名事务",
                        detail = TaskUpdateEngine.mergeDetail(
                            oldDetail = "",
                            detailReplace = proposal.patch.detailReplace,
                            detailAppend = proposal.patch.detailAppend
                        ),
                        category = proposal.patch.category ?: TaskCategory.LIFE,
                        sourceType = SourceType.SHARE_OCR,
                        sourceApp = proposal.sourceApp,
                        sourceQuote = proposal.evidenceQuote,
                        sourceTimestampMillis = proposal.sourceTimestampMillis ?: now,
                        deadlineMillis = deadline,
                        remindAtMillis = remindAt,
                        alarmRequestCode = TaskUpdateEngine.nextAlarmRequestCode(
                            oldRequestCode = 0,
                            taskId = proposal.evidenceQuote.hashCode().toLong(),
                            newVersion = 1,
                            nowMillis = now
                        ),
                        placeId = matchedPlace?.id,
                        placeKeyword = matchedPlace?.name ?: proposal.patch.placeKeyword
                    )
                    val id = taskDao.insert(newTask)
                    TaskReminderScheduler.scheduleReminder(ctx, newTask.copy(id = id))
                    _toastMessage.value = "已确认新建：${newTask.title}"
                }

                ProposalAction.UPDATE -> {
                    val old = proposal.targetTask ?: return@launch
                    val now = System.currentTimeMillis()
                    val result = TaskUpdateEngine.applyProposalUpdate(
                        old = old,
                        proposal = proposal,
                        knownPlaces = allPlaces,
                        nowMillis = now
                    )

                    // 1. 强制撤销旧定时闹钟，防止旧版本/旧时间误响
                    if (result.shouldCancelOldAlarm) {
                        TaskReminderScheduler.cancelReminder(ctx, result.oldAlarmRequestCode)
                    }
                    taskDao.update(result.updatedTask)
                    if (result.shouldScheduleNewAlarm) {
                        TaskReminderScheduler.scheduleReminder(ctx, result.updatedTask)
                    }
                    if (result.placeBindingCleared) {
                        _selectedTaskIds.value = _selectedTaskIds.value - result.updatedTask.id
                    }

                    // 2. 写入 task_revisions 变更审计表
                    revisionDao.insert(
                        TaskRevisionEntity(
                            taskId = result.updatedTask.id,
                            version = result.updatedTask.version,
                            changeSummary = result.changeSummary,
                            oldSnapshotJson = "地点:${old.placeKeyword ?: "-"} | 时间:${formatTime(old.deadlineMillis)} | 要求:${old.detail}",
                            newSnapshotJson = "地点:${result.updatedTask.placeKeyword ?: "-"} | 时间:${formatTime(result.updatedTask.deadlineMillis)} | 要求:${result.updatedTask.detail}",
                            evidenceQuote = proposal.evidenceQuote,
                            sourceApp = proposal.sourceApp
                        )
                    )
                    _toastMessage.value = buildString {
                        append("已更新至 v${result.updatedTask.version}，旧提醒已彻底撤销")
                        if (result.placeBindingCleared) {
                            append(" · 新地点待选点，已移出当前路线")
                        }
                    }
                }

                ProposalAction.DUPLICATE -> {
                    _toastMessage.value = "已自动去重合并，保留原事项"
                }

                ProposalAction.STALE_SOURCE -> {
                    _toastMessage.value = "已拦截过时旧消息，原新安排保持不变"
                }

                ProposalAction.IGNORE -> Unit
            }

            logDao.insert(
                CaptureLogEntity(
                    sourcePkg = proposal.sourceApp,
                    maskedSnippet = proposal.maskedPreview.ifBlank { masker.buildMaskedBundle(proposal.evidenceQuote, emptyList()).maskedText },
                    routeLayer = proposal.routeLayer,
                    userAction = UserFeedbackAction.ACCEPTED
                )
            )
            _pendingProposals.value = _pendingProposals.value - proposal
        }
    }

    fun dismissProposal(proposal: ParsedProposalItem) {
        viewModelScope.launch {
            logDao.insert(
                CaptureLogEntity(
                    sourcePkg = proposal.sourceApp,
                    maskedSnippet = proposal.maskedPreview,
                    routeLayer = proposal.routeLayer,
                    userAction = UserFeedbackAction.IGNORED
                )
            )
            _pendingProposals.value = _pendingProposals.value - proposal
        }
    }

    fun toggleSelectTaskForRoute(taskId: Long) {
        val current = _selectedTaskIds.value
        _selectedTaskIds.value = if (taskId in current) current - taskId else current + taskId
    }

    fun selectDestination(placeId: Long?) {
        _selectedDestinationId.value = placeId
    }

    /**
     * 演示/验收辅助：模拟走到某个校园地点 100m 围栏内，真实触发系统顺路合并通知卡
     */
    fun simulateArriveAtPlace(place: PlaceEntity) {
        _currentLocation.value = GeoPoint("当前位置 · ${place.name}附近", place.latitude, place.longitude)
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

    fun clearAllLocalData() {
        viewModelScope.launch {
            tasks.value.forEach { TaskReminderScheduler.cancelReminder(getApplication(), it.alarmRequestCode) }
            taskDao.clearAll()
            revisionDao.clearAll()
            logDao.clearAll()
            _selectedTaskIds.value = emptySet()
            _toastMessage.value = "已清空全部本地事项、历史记录与脱敏日志"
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
