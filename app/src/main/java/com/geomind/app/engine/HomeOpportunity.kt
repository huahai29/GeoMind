package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

data class LocationSample(val point: GeoPoint, val elapsedMillis: Long, val accuracyMeters: Float)

internal data class PreparationKey(val eventId: Long, val eventVersion: Int, val taskId: Long, val taskVersion: Int)
internal data class HomeOpportunity(
    val event: TaskEntity,
    val decision: DetourDecision,
    val printOptions: List<TaskEntity>,
    val selected: PreparationKey?
) {
    fun keyFor(task: TaskEntity) = PreparationKey(event.id, event.version, task.id, task.version)
}

private val arrival = Regex("答辩|上课|开会|会议|考试|面试|体测|集合|签到|讲座|实验课|到场")
private val remoteOrDue = Regex("线上|在线|网课|腾讯会议|远程|直播|提交|上传|截止|DDL|作业|提醒我", RegexOption.IGNORE_CASE)
private val remoteDetail = Regex("线上|在线会议|腾讯会议|远程|网课")
private val quickStop = Regex("取件|取快递|拿快递|还书|借书|取餐|拿外卖|取外卖|复印")
internal const val HOME_RESERVE_MINUTES = 5

internal fun TaskEntity.requiresArrival(): Boolean =
    category !in setOf(TaskCategory.DELIVERY, TaskCategory.BILL) &&
    !remoteOrDue.containsMatchIn(title) &&
    !remoteDetail.containsMatchIn(detail) && "打印" !in title && !quickStop.containsMatchIn(title) &&
    (arrival.containsMatchIn(title) || category == TaskCategory.CLASS_VENUE)

internal fun TaskEntity.errandMinutes() = when {
    "打印" in title -> 5
    category == TaskCategory.DELIVERY || quickStop.containsMatchIn(title) -> 3
    else -> 4
}

/** 仅使用本次会话的真实定位。地点名、提醒时间以及演示起点均不能替代到场证据。 */
internal fun RouteDetourEngine.homeOpportunity(
    tasks: List<TaskEntity>, places: List<PlaceEntity>, sample: LocationSample?,
    authorized: Boolean, now: Long, elapsed: Long, preparation: PreparationKey?,
    matrix: Map<String, WalkLegMetrics> = emptyMap()
): HomeOpportunity? {
    if (!authorized || sample == null || elapsed - sample.elapsedMillis !in 0L..120_000L ||
        sample.accuracyMeters !in 0.01f..50f) return null
    val locations = places.filter { it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
        (it.latitude != 0.0 || it.longitude != 0.0) }.associateBy { it.id }
    val active = tasks.filter { !it.isCompleted && it.cancelledAtMillis == null }
    val upcoming = active.filter { task ->
        val time = task.deadlineMillis ?: return@filter false
        time > now && time <= now + 120 * 60_000L &&
            task.requiresArrival()
    }
    val event = upcoming.minByOrNull { checkNotNull(it.deadlineMillis) } ?: return null
    if (upcoming.count { it.deadlineMillis == event.deadlineMillis } != 1) return null
    val target = locations[event.placeId] ?: return null
    val prints = mutableListOf<TaskEntity>()
    val errands = active.mapNotNull { task ->
        if (task.id == event.id || task.placeId !in locations || task in upcoming ||
            task.category == TaskCategory.BILL || remoteDetail.containsMatchIn(task.title)) return@mapNotNull null
        when {
            "打印" in task.title -> {
                prints.add(task)
                val required = preparation == PreparationKey(event.id, event.version, task.id, task.version)
                Errand(task, task.errandMinutes(), required)
            }
            task.category == TaskCategory.DELIVERY || quickStop.containsMatchIn(task.title) -> Errand(task, task.errandMinutes())
            else -> null
        }
    }
    if (errands.isEmpty()) return null
    val decision = decideRoute(sample.point, ArrivalTarget(target, checkNotNull(event.deadlineMillis),
        HOME_RESERVE_MINUTES), errands, locations, now, matrix)
    if (decision.advice == RouteAdvice.DIRECT) return null
    return HomeOpportunity(event, decision, prints, preparation.takeIf { errands.any { it.confirmedRequired } })
}
