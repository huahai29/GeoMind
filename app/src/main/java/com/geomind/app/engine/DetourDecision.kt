package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity

private const val MINUTE = 60_000L

/** 由调用方提供明确的线下到场要求，不能用提醒触发时间代替。 */
data class ArrivalTarget(val place: PlaceEntity, val arriveByMillis: Long, val reserveMinutes: Int) {
    init { require(reserveMinutes >= 0) }
}

data class Errand(
    val task: TaskEntity,
    val stayMinutes: Int,
    val confirmedRequired: Boolean = false
) {
    init { require(stayMinutes >= 0) }
}

enum class ArrivalRisk { COMFORTABLE, AT_RISK, TIGHT, LATE }
enum class RouteAdvice { DIRECT, DIRECT_LATE, REQUIRED_BLOCKED, DO_REQUIRED, DO_OPTIONAL, DO_BOTH }

data class TimedRoute(
    val plan: RoutePlanResult,
    val stayMinutes: Int,
    val arrivalMillis: Long,
    val slackMillis: Long,
    val risk: ArrivalRisk
) {
    val totalMinutes get() = plan.totalWalkMinutes + stayMinutes
    val extraMinutes get() = totalMinutes - checkNotNull(plan.directToDestMinutes)
    val fitsBudget get() = plan.isAllFeasible && slackMillis >= 0
}

data class DetourDecision(
    val advice: RouteAdvice,
    val direct: TimedRoute,
    // 受阻时保留试算结果供解释，缺少必要地点时没有可用路线。
    val via: TimedRoute? = null
)

/**
 * 先保证全部必要准备，再尝试加一件可选事项。必要准备尚未完成时，不用更近的取件替代。
 * 同一批输入使用相同的出发时刻和路网快照，不发起定位或网络请求。
 */
fun RouteDetourEngine.decideRoute(
    start: GeoPoint,
    target: ArrivalTarget,
    errands: List<Errand>,
    placeMap: Map<Long, PlaceEntity>,
    nowMillis: Long,
    walkMatrix: Map<String, WalkLegMetrics> = emptyMap()
): DetourDecision {
    fun evaluate(items: List<Errand>): TimedRoute {
        val plan = planRouteWithWalkMatrix(
            start, items.map { it.task }, placeMap, target.place, walkMatrix, nowMillis,
            stayMinutesById = items.associate { it.task.id to it.stayMinutes },
            preferFastest = true
        )
        val stay = items.sumOf { it.stayMinutes }
        val timing = plan.arrivalAt(nowMillis, stay, target.arriveByMillis, target.reserveMinutes)
        return TimedRoute(plan, stay, timing.arrivalMillis, timing.slackMillis, timing.risk)
    }

    val direct = evaluate(emptyList())
    if (direct.risk == ArrivalRisk.LATE) return DetourDecision(RouteAdvice.DIRECT_LATE, direct)
    val active = errands.filter { !it.task.isCompleted && it.task.cancelledAtMillis == null }
    require(active.distinctBy { it.task.id }.size == active.size) { "每个事项只能参与一次顺路决策" }
    val required = active.filter { it.confirmedRequired }
    fun located(item: Errand) = item.task.placeId?.let(placeMap::containsKey) == true
    val requiredOnly = if (required.isNotEmpty()) {
        val via = if (required.all(::located)) evaluate(required) else null
        if (via?.fitsBudget != true) return DetourDecision(RouteAdvice.REQUIRED_BLOCKED, direct, via)
        via
    } else null

    // 限制组合搜索规模，避免对每个备选事项反复进行大规模全排列。
    val best = if (required.size >= RouteDetourEngine.MAX_MATRIX_STOPS) null else active.asSequence()
        .filter { !it.confirmedRequired && located(it) }
        .map { item -> item to evaluate(required + item) }
        .filter { it.second.fitsBudget }
        .minWithOrNull(compareBy<Pair<Errand, TimedRoute>> { it.second.totalMinutes }
            .thenBy { it.first.task.deadlineMillis ?: Long.MAX_VALUE }
            .thenBy { it.first.task.id })?.second
    return when {
        best != null && requiredOnly != null -> DetourDecision(RouteAdvice.DO_BOTH, direct, best)
        best != null -> DetourDecision(RouteAdvice.DO_OPTIONAL, direct, best)
        requiredOnly != null -> DetourDecision(RouteAdvice.DO_REQUIRED, direct, requiredOnly)
        else -> DetourDecision(RouteAdvice.DIRECT, direct)
    }
}

data class ArrivalAssessment(
    val deadlineMillis: Long, val arrivalMillis: Long, val stayMinutes: Int,
    val slackMillis: Long, val risk: ArrivalRisk
)

internal fun RoutePlanResult.arrivalAt(
    now: Long, stay: Int, deadline: Long, reserve: Int = HOME_RESERVE_MINUTES
): ArrivalAssessment {
    val arrival = now + (totalWalkMinutes.toLong() + stay) * MINUTE
    val slack = deadline - arrival - reserve * MINUTE
    val risk = when {
        arrival > deadline -> ArrivalRisk.LATE
        slack < 5 * MINUTE -> ArrivalRisk.TIGHT
        slack < 10 * MINUTE -> ArrivalRisk.AT_RISK
        else -> ArrivalRisk.COMFORTABLE
    }
    return ArrivalAssessment(deadline, arrival, stay, slack, risk)
}

/** 手选路线保留所有勾选项，和首页共用到场判定，但不自动删减途经事项。 */
internal fun RouteDetourEngine.manualRoute(
    start: GeoPoint, errands: List<TaskEntity>, places: Map<Long, PlaceEntity>,
    destination: PlaceEntity?, event: TaskEntity?, matrix: Map<String, WalkLegMetrics>, now: Long
): RoutePlanResult {
    val deadline = event?.takeIf { destination != null && it.placeId == destination.id &&
        !it.isCompleted && it.cancelledAtMillis == null && it.requiresArrival() }?.deadlineMillis
    val stays = if (deadline != null) errands.associate { it.id to it.errandMinutes() } else emptyMap()
    val plan = planRouteWithWalkMatrix(start, errands, places, destination, matrix, now,
        stayMinutesById = stays, preferFastest = deadline != null)
    if (deadline == null) return plan
    val timing = plan.arrivalAt(now, plan.stops.sumOf { stays.getValue(it.task.id) }, deadline)
    return plan.copy(arrivalAssessment = timing, isAllFeasible = plan.isAllFeasible && timing.slackMillis >= 0)
}
