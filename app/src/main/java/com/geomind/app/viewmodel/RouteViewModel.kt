package com.geomind.app.viewmodel

import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Metric
import com.geomind.app.performance.Outcome
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.manualRoute
import com.geomind.app.engine.LocationUpdate
import com.geomind.app.engine.LocationSample
import com.geomind.app.engine.PreparationKey
import com.geomind.app.engine.homeOpportunity
import com.geomind.app.service.AmapStatus
import kotlinx.coroutines.flow.flatMapLatest
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.engine.WalkLegMetrics
import com.geomind.app.engine.WalkingRouteInputs
import com.geomind.app.engine.classifyLocationUpdate
import com.geomind.app.engine.walkingRouteRequest
import com.geomind.app.service.AmapAccess
import com.geomind.app.service.AmapWalkingRouteService
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RouteDestination(val placeId: Long, val taskId: Long? = null) {
    fun resolve(tasks: List<TaskEntity>): RouteDestination? {
        if (taskId == null) return this
        val task = tasks.find { it.id == taskId && !it.isCompleted && it.cancelledAtMillis == null } ?: return null
        return task.placeId?.let { copy(placeId = it) }
    }

    fun errands(ids: Set<Long>) = if (taskId == null) ids else ids - taskId
}

@dagger.hilt.android.lifecycle.HiltViewModel
internal class RouteViewModel @javax.inject.Inject constructor(
    private val session: ActivitySession,
    private val repository: TaskRepository,
    private val routeEngine: RouteDetourEngine,
    private val amapAccess: AmapAccess,
    private val amapRouteService: AmapWalkingRouteService
) : AndroidViewModel(session.application) {
    private val tasks = session.tasks
    private val places = session.places
    private val _toastMessage = session._toastMessage
    private val _selectedTaskIds = session._selectedTaskIds
    private val _routeDestination = session._routeDestination
    val amapStatus = amapAccess.status

    val selectedTaskIds: StateFlow<Set<Long>> = _selectedTaskIds.asStateFlow()

    val routeDestination: StateFlow<RouteDestination?> = _routeDestination.asStateFlow()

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

    private val homeFix = MutableStateFlow<LocationSample?>(null)
    private val preparation = MutableStateFlow<PreparationKey?>(null)
    fun selectPreparation(key: PreparationKey?) { preparation.value = key }

    // 首页订阅期间才检查授权和位置时效。没有样本时不启动定时器。
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val usableFix = combine(homeFix, amapStatus) { fix, status ->
        fix.takeIf { status == AmapStatus.READY }
    }.flatMapLatest { fix ->
        kotlinx.coroutines.flow.flow {
            if (fix != null) {
                while (true) {
                    val remaining = fix.elapsedMillis + 120_000L - android.os.SystemClock.elapsedRealtime()
                    if (remaining <= 0L || !amapRouteService.hasLocationPermission(session.application)) break
                    emit(fix)
                    kotlinx.coroutines.delay(minOf(remaining, 15_000L))
                }
            }
            emit(null)
        }
    }

    val homeOpportunity = combine(tasks, places, usableFix, preparation, _walkMatrix) {
        allTasks, allPlaces, fix, selected, matrix ->
        Diagnostics.measure(Metric.HOME, { if (it == null) Outcome.EMPTY else Outcome.OK }) {
            routeEngine.homeOpportunity(allTasks, allPlaces, fix, fix != null, System.currentTimeMillis(),
                android.os.SystemClock.elapsedRealtime(), selected, matrix)
        }
    }.flowOn(Dispatchers.Default)

    private data class RouteInputs(
        val allTasks: List<TaskEntity>,
        val allPlaces: List<PlaceEntity>,
        val selectedIds: Set<Long>,
        val destId: Long?,
        val event: TaskEntity?,
        val startPoint: GeoPoint
    )

    private val routeInputsFlow = combine(
        tasks,
        places,
        selectedTaskIds,
        routeDestination,
        routeStart
    ) { allTasks, allPlaces, selectedIds, destination, startPoint ->
        val target = destination?.resolve(allTasks)
        RouteInputs(allTasks, allPlaces, target?.errands(selectedIds) ?: selectedIds, target?.placeId,
            allTasks.firstOrNull { it.id == target?.taskId }, startPoint)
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
        Diagnostics.measure(Metric.PLAN, {
            when {
                it.stops.isEmpty() && it.destination == null -> Outcome.EMPTY
                it.distanceSource == com.geomind.app.engine.RouteDistanceSource.OFFLINE_ESTIMATE -> Outcome.ESTIMATE
                else -> Outcome.OK
            }
        }) {
            routeEngine.manualRoute(inputs.startPoint, chosen, placeMap, destination, inputs.event,
                walkMatrix, System.currentTimeMillis())
        }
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

    init {
        viewModelScope.launch {
            tasks.collect { active ->
                val current = _routeDestination.value ?: return@collect
                val resolved = current.resolve(active)
                if (resolved != current) {
                    _routeDestination.value = resolved
                    session.refreshRequests.trySend(Unit)
                }
            }
        }
        viewModelScope.launch {
            for (request in session.refreshRequests) refreshWalkingRoadNetwork(silent = true)
        }
    }

    fun toggleSelectTaskForRoute(taskId: Long) {
        if (taskId == _routeDestination.value?.taskId) return
        val current = _selectedTaskIds.value
        _selectedTaskIds.value = if (taskId in current) current - taskId else current + taskId
        refreshWalkingRoadNetwork(silent = true)
    }

    fun selectDestination(placeId: Long?) {
        _routeDestination.value = placeId?.let { RouteDestination(it) }
        refreshWalkingRoadNetwork(silent = true)
    }

    fun selectDestinationTask(taskId: Long) {
        val task = tasks.value.find { it.id == taskId && !it.isCompleted } ?: return
        val target = RouteDestination(task.placeId ?: return, taskId)
        _selectedTaskIds.value = target.errands(_selectedTaskIds.value)
        _routeDestination.value = target
        refreshWalkingRoadNetwork(silent = true)
    }

    private fun walkingRouteInputs() = WalkingRouteInputs(
        routeStart.value, _selectedTaskIds.value, _routeDestination.value?.placeId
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
                val allPlaces = repository.allPlaces()
                val placeMap = allPlaces.associateBy { it.id }
                val (start, selectedIds, destId) = request.inputs
                val tasksToVisit = repository.activeTasks()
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
                val fetched = Diagnostics.measure(Metric.ROAD, {
                    when {
                        it.requestedLegs == 0 -> Outcome.EMPTY
                        it.legs.isEmpty() -> Outcome.FAILED
                        it.legs.size < it.requestedLegs -> Outcome.PARTIAL
                        else -> Outcome.OK
                    }
                }) {
                    amapRouteService.fetchWalkMatrixForPlan(
                        context = getApplication(),
                        start = start,
                        stopPlaces = planned.stops.map { it.place },
                        destination = dest,
                        forceRefresh = request.forceRefresh
                    )
                }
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
        homeFix.value = null
        preparation.value = null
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
        homeFix.value = null
        val consentRevision = amapAccess.revision
        locationRefresh = viewModelScope.launch {
            _isLocating.value = true
            try {
                val res = Diagnostics.measure(Metric.LOCATION, { if (it.isSuccess) Outcome.OK else Outcome.FAILED }) {
                    amapRouteService.fetchCurrentLocation(getApplication())
                }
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

    private fun applyGpsFix(sample: LocationSample) {
        homeFix.value = sample
        val point = sample.point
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
     * 演示/验收辅助：模拟走到某个校园地点 100m 围栏内，真实触发系统顺路合并通知卡
     */
    fun simulateArriveAtPlace(place: PlaceEntity) {
        locationRefresh?.cancel()
        _isLocating.value = false
        val start = GeoPoint("模拟起点 · ${place.name}附近", place.latitude, place.longitude)
        _currentLocation.value = start
        routeStart.value = start
        hasGpsFix = false
        homeFix.value = null
        preparation.value = null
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
}
