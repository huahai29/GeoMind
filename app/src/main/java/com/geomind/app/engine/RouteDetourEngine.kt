package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    val routeLegs: List<WalkLegMetrics> = emptyList(),
    val arrivalAssessment: ArrivalAssessment? = null,
    val stopsFeasible: Boolean = isAllFeasible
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
        private const val EXACT_ORDER_LIMIT = 8
        private const val INSERTION_ORDER_LIMIT = 32
        private const val MILLIS_PER_MINUTE = 60_000L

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
        nowMillis: Long = System.currentTimeMillis(),
        stayMinutesById: Map<Long, Int> = emptyMap(),
        preferFastest: Boolean = false
    ): RoutePlanResult {
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        // 地点只记录关门时刻、没有开门时段。只规划本次出门，不能假定次日已重新营业。
        val closingTimes = mutableMapOf<Int, Long>()
        fun closesAt(hour: Int?) = hour?.takeIf { it in 0..23 }?.let { closeHour ->
            closingTimes.getOrPut(closeHour) {
                val boundary = if (closeHour == 0) date.plusDays(1).atStartOfDay(zone)
                    else date.atTime(closeHour, 0).atZone(zone)
                boundary.toInstant().toEpochMilli()
            }
        }
        val paired = selectedTasks.mapNotNull { task ->
            val place = task.placeId?.let { placeMap[it] } ?: return@mapNotNull null
            val stay = stayMinutesById[task.id] ?: DEFAULT_TASK_STAY_MINUTES
            require(stay >= 0)
            Visit(task, place, closesAt(place.closeHour), stay)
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
            val source = if (directMetric?.let { it.requiresWalking() && it.isRoadNetwork } == true) {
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

        // 大路线只查询离线顺序经过的路段；用同一估算矩阵排序，避免缺失备选路段改变顺序。
        val orderMatrix = if (paired.map { it.place.id }.distinct().size <= MAX_MATRIX_STOPS) {
            walkMatrix
        } else {
            emptyMap()
        }
        val ordered = orderVisits(start, paired, destination, nowMillis, orderMatrix, preferFastest)
        return evaluateOrder(start, ordered, destination, nowMillis, zone, directMetric, walkMatrix)
    }

    private data class Visit(val task: TaskEntity, val place: PlaceEntity, val closesAtMillis: Long?, val stayMinutes: Int) {
        val cutoffMillis = minOf(task.deadlineMillis ?: Long.MAX_VALUE, closesAtMillis ?: Long.MAX_VALUE)

        fun lateBy(finishMillis: Long): Long =
            if (finishMillis <= cutoffMillis) 0L else saturatingLateBy(finishMillis, cutoffMillis)
    }

    /** 每项只按其最严边界计一次，先少错过，再少迟到，最后按模式比较含终点的步行时间或距离。 */
    private data class OrderCost(val missed: Int, val lateMillis: Long, val minutes: Long, val meters: Long) : Comparable<OrderCost> {
        override fun compareTo(other: OrderCost): Int =
            missed.compareTo(other.missed).takeUnless { it == 0 }
                ?: lateMillis.compareTo(other.lateMillis).takeUnless { it == 0 }
                ?: minutes.compareTo(other.minutes).takeUnless { it == 0 }
                ?: meters.compareTo(other.meters)
    }

    private fun WalkLegMetrics.requiresWalking() = distanceMeters != 0 || durationMinutes != 0

    private fun orderVisits(
        start: GeoPoint,
        visits: List<Visit>,
        destination: PlaceEntity?,
        nowMillis: Long,
        walkMatrix: Map<String, WalkLegMetrics>,
        preferFastest: Boolean
    ): List<Visit> {
        val points = listOf(start) + visits.map { GeoPoint(it.place.name, it.place.latitude, it.place.longitude) } +
            listOfNotNull(destination?.let { GeoPoint(it.name, it.latitude, it.longitude) })
        fun leg(from: Int, to: Int): WalkLegMetrics {
            val a = points[from]
            val b = points[to]
            return resolveLeg(a.latitude, a.longitude, b.latitude, b.longitude, walkMatrix)
        }
        val legs = if (visits.size <= INSERTION_ORDER_LIMIT) {
            Array(visits.size + 1) { from -> Array(points.size) { to -> leg(from, to) } }
        } else null
        fun lookup(from: Int, to: Int) = legs?.get(from)?.get(to) ?: leg(from, to)
        fun score(order: IntArray): OrderCost {
            var from = 0
            var meters = 0L
            var finishMillis = nowMillis
            var missed = 0
            var late = 0L
            for (index in order) {
                val to = index + 1
                val metric = lookup(from, to)
                meters += metric.distanceMeters
                finishMillis += (metric.durationMinutes.toLong() + visits[index].stayMinutes) * MILLIS_PER_MINUTE
                val tardiness = visits[index].lateBy(finishMillis)
                if (tardiness > 0) {
                    missed++
                    late += tardiness.coerceAtMost(Long.MAX_VALUE - late)
                }
                from = to
            }
            val lastLeg = destination?.let { lookup(from, points.lastIndex) }
            val minutes = (finishMillis - nowMillis) / MILLIS_PER_MINUTE + (lastLeg?.durationMinutes ?: 0)
            return OrderCost(missed, late, if (preferFastest) minutes else 0L, meters + (lastLeg?.distanceMeters ?: 0))
        }

        val indices = visits.indices
        val ordered = if (visits.size <= EXACT_ORDER_LIMIT) {
            exactOrder(visits.size, ::score)
        } else {
            var from = 0
            val remaining = indices.toMutableList()
            val nearest = IntArray(visits.size) {
                val next = remaining.minByOrNull { lookup(from, it + 1).distanceMeters }!!
                remaining.remove(next)
                from = next + 1
                next
            }
            val earliest = indices.sortedBy { visits[it].cutoffMillis }
            val deadlineFirst = if (visits.size <= INSERTION_ORDER_LIMIT) {
                // 由最紧迫事项起步，把后续事项插到整体最可行的位置。
                earliest.fold(IntArray(0)) { partial, index ->
                    var best: IntArray? = null
                    var bestCost: OrderCost? = null
                    for (position in 0..partial.size) {
                        val trial = IntArray(partial.size + 1) { slot ->
                            when {
                                slot < position -> partial[slot]
                                slot == position -> index
                                else -> partial[slot - 1]
                            }
                        }
                        val cost = score(trial)
                        if (bestCost == null || cost < bestCost) {
                            best = trial
                            bestCost = cost
                        }
                    }
                    checkNotNull(best)
                }
            } else earliest.toIntArray() // 超长列表仅比较两个种子，不增加三次方复杂度。
            if (score(deadlineFirst) < score(nearest)) deadlineFirst else nearest
        }
        return ordered.map { visits[it] }
    }

    private fun exactOrder(size: Int, score: (IntArray) -> OrderCost): IntArray {
        val order = IntArray(size)
        val used = BooleanArray(size)
        var bestOrder = IntArray(size)
        var bestCost: OrderCost? = null
        fun permute(depth: Int) {
            if (depth == size) {
                val cost = score(order)
                val previous = bestCost
                if (previous == null || cost < previous) {
                    bestCost = cost
                    bestOrder = order.copyOf()
                }
                return
            }
            for (index in 0 until size) {
                if (!used[index]) {
                    used[index] = true
                    order[depth] = index
                    permute(depth + 1)
                    used[index] = false
                }
            }
        }
        permute(0)
        return bestOrder
    }

    private fun resolveLeg(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
        walkMatrix: Map<String, WalkLegMetrics>
    ): WalkLegMetrics {
        val samePoint = lat1 == lat2 && lon1 == lon2
        if (!samePoint && walkMatrix.isNotEmpty()) {
            walkMatrix[legKey(lat1, lon1, lat2, lon2)]?.let { return it }
        }
        val estMeters = walkDistanceMeters(lat1, lon1, lat2, lon2)
        return WalkLegMetrics(
            distanceMeters = estMeters,
            durationMinutes = toWalkMinutes(estMeters),
            polylinePoints = listOf(GeoPoint("", lat1, lon1), GeoPoint("", lat2, lon2)),
            isRoadNetwork = false
        )
    }

    private fun evaluateOrder(
        start: GeoPoint,
        order: List<Visit>,
        destination: PlaceEntity?,
        nowMillis: Long,
        zone: ZoneId,
        directMetric: WalkLegMetrics?,
        walkMatrix: Map<String, WalkLegMetrics>
    ): RoutePlanResult {
        val stops = mutableListOf<PlannedStop>()
        val combinedPolyline = mutableListOf<GeoPoint>()
        var curLat = start.latitude
        var curLng = start.longitude
        var totalMeters = 0
        var totalWalkMin = 0
        var elapsedMin = 0L
        var allFeasible = true
        val routeLegs = mutableListOf<WalkLegMetrics>()

        val closingFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        for (visit in order) {
            val (task, place, closesAt) = visit
            val leg = resolveLeg(curLat, curLng, place.latitude, place.longitude, walkMatrix)
            routeLegs.add(leg)
            appendPolyline(combinedPolyline, leg.polylinePoints)

            totalMeters += leg.distanceMeters
            totalWalkMin += leg.durationMinutes
            elapsedMin += leg.durationMinutes
            val arrivalAt = nowMillis + elapsedMin * MILLIS_PER_MINUTE
            val finishAt = arrivalAt + visit.stayMinutes * MILLIS_PER_MINUTE
            val arrival = Instant.ofEpochMilli(arrivalAt).atZone(zone)
            val arrivalMin = arrival.hour * 60 + arrival.minute

            val warnings = mutableListOf<String>()
            if (visit.lateBy(finishAt) > 0L) allFeasible = false
            closesAt?.let { cutoff ->
                val closingHour = Instant.ofEpochMilli(cutoff).atZone(zone).format(closingFormat)
                when {
                    finishAt > cutoff -> warnings.add("预计无法在 ${closingHour} 关门前办完")
                    cutoff - finishAt <= 25 * MILLIS_PER_MINUTE ->
                        warnings.add("预计办完距 ${closingHour} 关门约 ${(cutoff - finishAt) / MILLIS_PER_MINUTE} 分钟")
                }
            }
            task.deadlineMillis?.let { deadline ->
                if (finishAt > deadline) {
                    val late = saturatingLateBy(finishAt, deadline)
                    val lateMinutes = late / MILLIS_PER_MINUTE + if (late % MILLIS_PER_MINUTE == 0L) 0 else 1
                    warnings.add("预计办完时超过截止 ${lateMinutes} 分钟")
                }
            }

            stops.add(
                PlannedStop(
                    task = task,
                    place = place,
                    legDistanceMeters = leg.distanceMeters,
                    legWalkMinutes = leg.durationMinutes,
                    arrivalMinuteOfDay = arrivalMin,
                    closeWarning = warnings.joinToString(" · ").takeIf { it.isNotEmpty() },
                    isRoadNetworkLeg = leg.isRoadNetwork
                )
            )
            elapsedMin += visit.stayMinutes
            curLat = place.latitude
            curLng = place.longitude
        }

        val finalLeg = destination?.let {
            resolveLeg(curLat, curLng, it.latitude, it.longitude, walkMatrix)
        }
        if (finalLeg != null) {
            routeLegs.add(finalLeg)
            appendPolyline(combinedPolyline, finalLeg.polylinePoints)
        }

        val finalLegMeters = finalLeg?.distanceMeters ?: 0
        val finalLegMin = finalLeg?.durationMinutes ?: 0
        totalMeters += finalLegMeters
        totalWalkMin += finalLegMin

        val directMin = directMetric?.durationMinutes
        val detour = directMin?.let { (totalWalkMin - it).coerceAtLeast(0) }

        val hasRoadLeg = routeLegs.any { it.requiresWalking() && it.isRoadNetwork }
        val fullyOnRoad = hasRoadLeg && routeLegs.all { !it.requiresWalking() || it.isRoadNetwork } &&
            (directMetric == null || !directMetric.requiresWalking() || directMetric.isRoadNetwork)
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
            distanceSource = if (fullyOnRoad) {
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

// 若遗留截止时间早到无法以 Long 表示差值，仍须把它视为已过期。
private fun saturatingLateBy(finishAt: Long, cutoff: Long): Long =
    (finishAt - cutoff).takeIf { it >= 0 } ?: Long.MAX_VALUE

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
