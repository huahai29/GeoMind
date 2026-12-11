package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import java.util.Calendar
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoPoint(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

data class PlannedStop(
    val task: TaskEntity,
    val place: PlaceEntity,
    val legDistanceMeters: Int,
    val legWalkMinutes: Int,
    val arrivalMinuteOfDay: Int,
    val closeWarning: String? = null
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
    val isAllFeasible: Boolean
)

/**
 * 纯本地离线「自选待办 + 下一站」顺路路线规划引擎
 *
 * 特点：
 * - 100% 本地离线计算，不调用大模型，零网络延迟；
 * - 支持自由勾选本次出门想办的若干待办 + 可选终点“下一站”（如回宿舍/去三教）；
 * - 当勾选待办数 <= 7 时使用全排列精确求最优，同时纳入闭馆时间与截止紧迫度惩罚；
 * - 显式计算“绕行代价（detourMinutes）”与“关门前是否来得及”，告别伪顺路。
 */
class RouteDetourEngine {

    companion object {
        // 校园正常步行速度：约 1.25 m/s (75 m/min)，包含红绿灯/校园小路曲折系数 1.25
        private const val WALK_METERS_PER_MINUTE = 75.0
        private const val PATH_TORTUOSITY_FACTOR = 1.25
        private const val DEFAULT_TASK_STAY_MINUTES = 4
    }

    fun planRoute(
        start: GeoPoint,
        selectedTasks: List<TaskEntity>,
        placeMap: Map<Long, PlaceEntity>,
        destination: PlaceEntity? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): RoutePlanResult {
        val paired = selectedTasks.mapNotNull { task ->
            val place = task.placeId?.let { placeMap[it] } ?: return@mapNotNull null
            task to place
        }

        val directDist = destination?.let {
            walkDistanceMeters(start.latitude, start.longitude, it.latitude, it.longitude)
        }
        val directMin = directDist?.let { toWalkMinutes(it) }

        if (paired.isEmpty()) {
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
                isAllFeasible = true
            )
        }

        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val startMinuteOfDay = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)

        val ordered = if (paired.size <= 7) {
            findExactBestOrder(start, paired, destination, startMinuteOfDay, nowMillis)
        } else {
            findGreedyOrder(start, paired)
        }

        return evaluateOrder(start, ordered, destination, startMinuteOfDay, directMin)
    }

    private fun findExactBestOrder(
        start: GeoPoint,
        items: List<Pair<TaskEntity, PlaceEntity>>,
        destination: PlaceEntity?,
        startMinuteOfDay: Int,
        nowMillis: Long
    ): List<Pair<TaskEntity, PlaceEntity>> {
        var bestOrder = items
        var bestCost = Double.MAX_VALUE

        fun permute(current: MutableList<Pair<TaskEntity, PlaceEntity>>, used: BooleanArray) {
            if (current.size == items.size) {
                val cost = computeOrderCost(start, current, destination, startMinuteOfDay, nowMillis)
                if (cost < bestCost) {
                    bestCost = cost
                    bestOrder = current.toList()
                }
                return
            }
            for (i in items.indices) {
                if (!used[i]) {
                    used[i] = true
                    current.add(items[i])
                    permute(current, used)
                    current.removeAt(current.lastIndex)
                    used[i] = false
                }
            }
        }
        permute(mutableListOf(), BooleanArray(items.size))
        return bestOrder
    }

    private fun findGreedyOrder(
        start: GeoPoint,
        items: List<Pair<TaskEntity, PlaceEntity>>
    ): List<Pair<TaskEntity, PlaceEntity>> {
        val remaining = items.toMutableList()
        val result = mutableListOf<Pair<TaskEntity, PlaceEntity>>()
        var curLat = start.latitude
        var curLng = start.longitude
        while (remaining.isNotEmpty()) {
            val next = remaining.minByOrNull { (_, place) ->
                walkDistanceMeters(curLat, curLng, place.latitude, place.longitude)
            }!!
            result.add(next)
            remaining.remove(next)
            curLat = next.second.latitude
            curLng = next.second.longitude
        }
        return result
    }

    private fun computeOrderCost(
        start: GeoPoint,
        order: List<Pair<TaskEntity, PlaceEntity>>,
        destination: PlaceEntity?,
        startMinuteOfDay: Int,
        nowMillis: Long
    ): Double {
        var totalMeters = 0.0
        var elapsedMin = 0
        var penalty = 0.0
        var curLat = start.latitude
        var curLng = start.longitude

        for ((task, place) in order) {
            val d = walkDistanceMeters(curLat, curLng, place.latitude, place.longitude)
            val walkMin = toWalkMinutes(d)
            totalMeters += d
            elapsedMin += walkMin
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
            curLat = place.latitude
            curLng = place.longitude
        }

        if (destination != null) {
            totalMeters += walkDistanceMeters(curLat, curLng, destination.latitude, destination.longitude)
        }
        return totalMeters + penalty
    }

    private fun evaluateOrder(
        start: GeoPoint,
        order: List<Pair<TaskEntity, PlaceEntity>>,
        destination: PlaceEntity?,
        startMinuteOfDay: Int,
        directMin: Int?
    ): RoutePlanResult {
        val stops = mutableListOf<PlannedStop>()
        var curLat = start.latitude
        var curLng = start.longitude
        var totalMeters = 0
        var totalWalkMin = 0
        var elapsedMin = 0
        var allFeasible = true

        for ((task, place) in order) {
            val legMeters = walkDistanceMeters(curLat, curLng, place.latitude, place.longitude)
            val legMin = toWalkMinutes(legMeters)
            totalMeters += legMeters
            totalWalkMin += legMin
            elapsedMin += legMin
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

            stops.add(
                PlannedStop(
                    task = task,
                    place = place,
                    legDistanceMeters = legMeters,
                    legWalkMinutes = legMin,
                    arrivalMinuteOfDay = arrivalMin,
                    closeWarning = warning
                )
            )
            elapsedMin += DEFAULT_TASK_STAY_MINUTES
            curLat = place.latitude
            curLng = place.longitude
        }

        val finalLegMeters = destination?.let {
            walkDistanceMeters(curLat, curLng, it.latitude, it.longitude)
        } ?: 0
        val finalLegMin = if (destination != null) toWalkMinutes(finalLegMeters) else 0
        totalMeters += finalLegMeters
        totalWalkMin += finalLegMin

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
            isAllFeasible = allFeasible
        )
    }

    fun walkDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val earthRadius = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return (earthRadius * c * PATH_TORTUOSITY_FACTOR).roundToInt()
    }

    private fun toWalkMinutes(meters: Int): Int {
        if (meters <= 15) return 0
        return (meters / WALK_METERS_PER_MINUTE).roundToInt().coerceAtLeast(1)
    }
}
