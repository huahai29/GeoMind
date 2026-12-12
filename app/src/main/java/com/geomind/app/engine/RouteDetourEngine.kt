package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import java.util.Calendar
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class RouteDistanceSource(val badgeLabel: String) {
    /**
     * 全部路段均来自高德真实步行路网（已绕行校园围墙/校门/河道）
     */
    AMAP_WALK_ROADNET("高德步行路网"),

    /**
     * 无步行路网或部分路段离线降级，按直线距离 × 曲折系数估算
     */
    OFFLINE_ESTIMATE("离线直线估算")
}

data class GeoPoint(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

/**
 * 单段步行路网指标（可由高德 WalkPath 填充，缺失时降级为离线估算）
 */
data class WalkLegMetrics(
    val distanceMeters: Int,
    val durationMinutes: Int,
    val polylinePoints: List<GeoPoint> = emptyList(),
    val isRoadNetwork: Boolean = true
)

data class PlannedStop(
    val task: TaskEntity,
    val place: PlaceEntity,
    val legDistanceMeters: Int,
    val legWalkMinutes: Int,
    val arrivalMinuteOfDay: Int,
    val closeWarning: String? = null,
    val isRoadNetworkLeg: Boolean = false
)

data class RoutePlanResult(
    val startPoint: GeoPoint,
    val destination: PlaceEntity?,
    val stops: List<PlannedStop>,
    val finalLegMeters: Int,
    val finalLegMinutes: Int,
    val totalDistanceMeters: Int,
    val totalWalkMinutes: Int,
    val directToDestMinutes: Int?,
    val detourMinutes: Int?, // 相对直接去“下一站”多绕行了多少分钟
    val isAllFeasible: Boolean,
    val distanceSource: RouteDistanceSource = RouteDistanceSource.OFFLINE_ESTIMATE,
    val routePolyline: List<GeoPoint> = emptyList(),
    val routeLegs: List<WalkLegMetrics> = emptyList()
)

/**
 * 纯本地离线「自选待办 + 下一站」顺路路线规划引擎（支持 Phase 3A 真实步行路网矩阵注入）：
 * - 100% 本地算法排序，绝不调用大模型；
 * - 注入高德步行路网矩阵后，按真实校园围墙/校门步行距离与耗时排出最优顺序并输出真实步行轨迹；
 * - 无网络或部分路段缺失时自动降级为直线曲折系数估算，且诚实标注 distanceSource = OFFLINE_ESTIMATE。
 */
class RouteDetourEngine {

    companion object {
        const val MAX_MATRIX_STOPS = 4
        private const val WALK_METERS_PER_MINUTE = 75.0
        private const val PATH_TORTUOSITY_FACTOR = 1.25
        private const val DEFAULT_TASK_STAY_MINUTES = 4

        fun legKey(lat1: Double, lon1: Double, lat2: Double, lon2: Double): String =
            String.format(Locale.US, "%.5f,%.5f->%.5f,%.5f", lat1, lon1, lat2, lon2)
    }

    fun planRoute(
        start: GeoPoint,
        selectedTasks: List<TaskEntity>,
        placeMap: Map<Long, PlaceEntity>,
        destination: PlaceEntity? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): RoutePlanResult = planRouteWithWalkMatrix(
        start = start,
        selectedTasks = selectedTasks,
        placeMap = placeMap,
        destination = destination,
        walkMatrix = emptyMap(),
        nowMillis = nowMillis
    )

    fun planRouteWithWalkMatrix(
        start: GeoPoint,
        selectedTasks: List<TaskEntity>,
        placeMap: Map<Long, PlaceEntity>,
        destination: PlaceEntity? = null,
        walkMatrix: Map<String, WalkLegMetrics> = emptyMap(),
        nowMillis: Long = System.currentTimeMillis()
    ): RoutePlanResult {
        val paired = selectedTasks.mapNotNull { task ->
            val place = task.placeId?.let { placeMap[it] } ?: return@mapNotNull null
            task to place
        }

        val directMetric = destination?.let {
            resolveLeg(start.latitude, start.longitude, it.latitude, it.longitude, walkMatrix)
        }
        val directDist = directMetric?.distanceMeters
        val directMin = directMetric?.durationMinutes

        if (paired.isEmpty()) {
            val poly = directMetric?.polylinePoints?.takeIf { it.isNotEmpty() }
                ?: listOfNotNull(
                    start,
                    destination?.let { GeoPoint(it.name, it.latitude, it.longitude) }
                )
            val source = if (directMetric != null && directMetric.isRoadNetwork) {
                RouteDistanceSource.AMAP_WALK_ROADNET
            } else {
                RouteDistanceSource.OFFLINE_ESTIMATE
            }
            return RoutePlanResult(
                startPoint = start,
                destination = destination,
                stops = emptyList(),
                finalLegMeters = directDist ?: 0,
                finalLegMinutes = directMin ?: 0,
                totalDistanceMeters = directDist ?: 0,
                totalWalkMinutes = directMin ?: 0,
                directToDestMinutes = directMin,
                detourMinutes = if (directMin != null) 0 else null,
                isAllFeasible = true,
                distanceSource = source,
                routePolyline = poly,
                routeLegs = listOfNotNull(directMetric)
            )
        }

        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val startMinuteOfDay = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)

        // 大路线只查询离线排序选出的路段，避免因缺失的备选路段改变这个顺序。
        val orderMatrix = if (paired.map { it.second.id }.distinct().size <= MAX_MATRIX_STOPS) {
            walkMatrix
        } else {
            emptyMap()
        }
        val ordered = if (paired.size <= 7) {
            findExactBestOrder(start, paired, destination, startMinuteOfDay, nowMillis, orderMatrix)
        } else {
            findGreedyOrder(start, paired, orderMatrix)
        }

        return evaluateOrder(start, ordered, destination, startMinuteOfDay, nowMillis, directMetric, walkMatrix)
    }

    private fun resolveLeg(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
        walkMatrix: Map<String, WalkLegMetrics>
    ): WalkLegMetrics {
        walkMatrix[legKey(lat1, lon1, lat2, lon2)]?.let { return it }
        val estMeters = walkDistanceMeters(lat1, lon1, lat2, lon2)
        val samePoint = lat1 == lat2 && lon1 == lon2
        return WalkLegMetrics(
            distanceMeters = estMeters,
            durationMinutes = toWalkMinutes(estMeters),
            polylinePoints = listOf(GeoPoint("", lat1, lon1), GeoPoint("", lat2, lon2)),
            isRoadNetwork = samePoint
        )
    }

    private fun findExactBestOrder(
        start: GeoPoint,
        items: List<Pair<TaskEntity, PlaceEntity>>,
        destination: PlaceEntity?,
        startMinuteOfDay: Int,
        nowMillis: Long,
        walkMatrix: Map<String, WalkLegMetrics>
    ): List<Pair<TaskEntity, PlaceEntity>> {
        // 下标 0 为起点，1..n 为各事项，最后一个可选下标为终点。
        val points = listOf(start) + items.map { (_, p) -> GeoPoint(p.name, p.latitude, p.longitude) } +
            listOfNotNull(destination?.let { GeoPoint(it.name, it.latitude, it.longitude) })
        val legs = Array(items.size + 1) { i ->
            val from = points[i]
            Array(points.size) { j ->
                val to = points[j]
                resolveLeg(from.latitude, from.longitude, to.latitude, to.longitude, walkMatrix)
            }
        }
        val order = IntArray(items.size)
        val used = BooleanArray(items.size)
        var bestOrder = items
        var bestCost = Double.MAX_VALUE

        fun permute(depth: Int) {
            if (depth == items.size) {
                val cost = computeOrderCost(items, order, legs, startMinuteOfDay, nowMillis)
                if (cost < bestCost) {
                    bestCost = cost
                    bestOrder = order.map { items[it] }
                }
                return
            }
            for (i in items.indices) {
                if (!used[i]) {
                    used[i] = true
                    order[depth] = i
                    permute(depth + 1)
                    used[i] = false
                }
            }
        }
        permute(0)
        return bestOrder
    }

    private fun findGreedyOrder(
        start: GeoPoint,
        items: List<Pair<TaskEntity, PlaceEntity>>,
        walkMatrix: Map<String, WalkLegMetrics>
    ): List<Pair<TaskEntity, PlaceEntity>> {
        val remaining = items.toMutableList()
        val result = mutableListOf<Pair<TaskEntity, PlaceEntity>>()
        var curLat = start.latitude
        var curLng = start.longitude
        while (remaining.isNotEmpty()) {
            val next = remaining.minByOrNull { (_, place) ->
                resolveLeg(curLat, curLng, place.latitude, place.longitude, walkMatrix).distanceMeters
            }!!
            result.add(next)
            remaining.remove(next)
            curLat = next.second.latitude
            curLng = next.second.longitude
        }
        return result
    }

    private fun computeOrderCost(
        items: List<Pair<TaskEntity, PlaceEntity>>,
        order: IntArray,
        legs: Array<Array<WalkLegMetrics>>,
        startMinuteOfDay: Int,
        nowMillis: Long
    ): Double {
        var totalMeters = 0.0
        var elapsedMin = 0
        var penalty = 0.0
        var from = 0

        for (index in order) {
            val (task, place) = items[index]
            val leg = legs[from][index + 1]
            totalMeters += leg.distanceMeters
            elapsedMin += leg.durationMinutes
            val arrivalMin = startMinuteOfDay + elapsedMin

            // 闭馆时间硬惩罚：若到达时已超过关门时间，大幅加权以优先安排快关门的地点
            place.closeHour?.let { closeH ->
                val closeMin = closeH * 60
                if (arrivalMin > closeMin - 10) {
                    penalty += 5000.0 + (arrivalMin - closeMin) * 100.0
                }
            }
            // 截止时间紧迫度惩罚
            task.deadlineMillis?.let { ddl ->
                val arriveMillis = nowMillis + elapsedMin * 60_000L
                if (arriveMillis > ddl) {
                    penalty += 4000.0
                }
            }
            elapsedMin += DEFAULT_TASK_STAY_MINUTES
            from = index + 1
        }

        legs[from].getOrNull(items.size + 1)?.let { totalMeters += it.distanceMeters }
        return totalMeters + penalty
    }

    private fun evaluateOrder(
        start: GeoPoint,
        order: List<Pair<TaskEntity, PlaceEntity>>,
        destination: PlaceEntity?,
        startMinuteOfDay: Int,
        nowMillis: Long,
        directMetric: WalkLegMetrics?,
        walkMatrix: Map<String, WalkLegMetrics>
    ): RoutePlanResult {
        val stops = mutableListOf<PlannedStop>()
        val combinedPolyline = mutableListOf<GeoPoint>()
        var curLat = start.latitude
        var curLng = start.longitude
        var totalMeters = 0
        var totalWalkMin = 0
        var elapsedMin = 0
        var allFeasible = true
        var allRoadNetwork = (directMetric == null || directMetric.isRoadNetwork)
        val routeLegs = mutableListOf<WalkLegMetrics>()

        for ((task, place) in order) {
            val leg = resolveLeg(curLat, curLng, place.latitude, place.longitude, walkMatrix)
            routeLegs.add(leg)
            if (!leg.isRoadNetwork) allRoadNetwork = false
            appendPolyline(combinedPolyline, leg.polylinePoints)

            totalMeters += leg.distanceMeters
            totalWalkMin += leg.durationMinutes
            elapsedMin += leg.durationMinutes
            val arrivalMin = startMinuteOfDay + elapsedMin

            var warning: String? = null
            place.closeHour?.let { closeH ->
                val closeMin = closeH * 60
                val left = closeMin - arrivalMin
                when {
                    left <= 0 -> {
                        warning = "预计到达已超过 ${closeH}:00 关门时间"
                        allFeasible = false
                    }
                    left <= 25 -> {
                        warning = "距 ${closeH}:00 关门仅剩约 ${left} 分钟，建议优先"
                    }
                }
            }
            task.deadlineMillis?.let { deadline ->
                val late = nowMillis + elapsedMin * 60_000L - deadline
                if (late > 0) {
                    allFeasible = false
                    warning = listOfNotNull(warning, "预计迟到 ${(late + 59_999L) / 60_000L} 分钟").joinToString(" · ")
                }
            }

            stops.add(
                PlannedStop(
                    task = task,
                    place = place,
                    legDistanceMeters = leg.distanceMeters,
                    legWalkMinutes = leg.durationMinutes,
                    arrivalMinuteOfDay = arrivalMin,
                    closeWarning = warning,
                    isRoadNetworkLeg = leg.isRoadNetwork
                )
            )
            elapsedMin += DEFAULT_TASK_STAY_MINUTES
            curLat = place.latitude
            curLng = place.longitude
        }

        val finalLeg = destination?.let {
            resolveLeg(curLat, curLng, it.latitude, it.longitude, walkMatrix)
        }
        if (finalLeg != null) {
            routeLegs.add(finalLeg)
            if (!finalLeg.isRoadNetwork) allRoadNetwork = false
            appendPolyline(combinedPolyline, finalLeg.polylinePoints)
        }

        val finalLegMeters = finalLeg?.distanceMeters ?: 0
        val finalLegMin = finalLeg?.durationMinutes ?: 0
        totalMeters += finalLegMeters
        totalWalkMin += finalLegMin

        val directMin = directMetric?.durationMinutes
        val detour = directMin?.let { (totalWalkMin - it).coerceAtLeast(0) }

        return RoutePlanResult(
            startPoint = start,
            destination = destination,
            stops = stops,
            finalLegMeters = finalLegMeters,
            finalLegMinutes = finalLegMin,
            totalDistanceMeters = totalMeters,
            totalWalkMinutes = totalWalkMin,
            directToDestMinutes = directMin,
            detourMinutes = detour,
            isAllFeasible = allFeasible,
            distanceSource = if (allRoadNetwork) {
                RouteDistanceSource.AMAP_WALK_ROADNET
            } else {
                RouteDistanceSource.OFFLINE_ESTIMATE
            },
            routePolyline = combinedPolyline,
            routeLegs = routeLegs
        )
    }

    private fun appendPolyline(target: MutableList<GeoPoint>, segment: List<GeoPoint>) {
        if (segment.isEmpty()) return
        for (pt in segment) {
            val last = target.lastOrNull()
            if (last == null || last.latitude != pt.latitude || last.longitude != pt.longitude) {
                target.add(pt)
            }
        }
    }

    fun walkDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        return (straightDistanceMeters(lat1, lon1, lat2, lon2) * PATH_TORTUOSITY_FACTOR).roundToInt()
    }

    private fun toWalkMinutes(meters: Int): Int {
        if (meters <= 15) return 0
        return (meters / WALK_METERS_PER_MINUTE).roundToInt().coerceAtLeast(1)
    }
}

private fun straightDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val earthRadius = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = (sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2) * sin(dLon / 2)).coerceIn(0.0, 1.0)
    return earthRadius * 2 * atan2(sqrt(a), sqrt(1 - a))
}

internal enum class LocationUpdate { IGNORE, MARKER_ONLY, REPLAN }

internal fun classifyLocationUpdate(previousFix: GeoPoint?, routeStart: GeoPoint, fix: GeoPoint): LocationUpdate {
    fun distanceFrom(point: GeoPoint) = straightDistanceMeters(point.latitude, point.longitude, fix.latitude, fix.longitude)
    return when {
        previousFix == null || distanceFrom(routeStart) > 20.0 -> LocationUpdate.REPLAN
        distanceFrom(previousFix) >= 5.0 -> LocationUpdate.MARKER_ONLY
        else -> LocationUpdate.IGNORE
    }
}
