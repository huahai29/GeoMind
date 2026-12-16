package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.WalkLegMetrics
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteConstraintsTest {
    private val engine = RouteDetourEngine()
    private val start = GeoPoint("起点", 24.6, 118.3)

    @Test
    fun twoStopRouteChoosesFeasibleOrderEvenWhenItCostsMoreWalking() {
        val now = at(12, 0)
        val near = place(1, 118.3001)
        val urgent = place(2, 118.301)
        val destination = place(3, 118.3015)
        val matrix = mapOf(
            leg(start.longitude, near.longitude, 10, 0),
            leg(near.longitude, urgent.longitude, 100, 10),
            leg(start.longitude, urgent.longitude, 100, 1),
            leg(urgent.longitude, near.longitude, 5_500, 70),
            leg(near.longitude, destination.longitude, 25, 1),
            leg(urgent.longitude, destination.longitude, 30, 1),
            leg(start.longitude, destination.longitude, 45, 1)
        )
        val tasks = listOf(task(near), task(urgent, deadline = now + 5 * MINUTE))
        val plan = engine.planRouteWithWalkMatrix(start, tasks, mapOf(1L to near, 2L to urgent),
            destination, matrix, now)
        assertTrue(plan.isAllFeasible)
        assertEquals(listOf(2L, 1L), plan.stops.map { it.task.id })
        assertEquals(5_625, plan.totalDistanceMeters)
        assertSame(destination, plan.destination)
    }

    @Test
    fun shortestFeasibleOrderAccountsForTheFinalLeg() {
        val first = place(1, 118.3001)
        val second = place(2, 118.301)
        val destination = place(3, 118.3015)
        val matrix = mapOf(
            leg(start.longitude, first.longitude, 10, 1),
            leg(start.longitude, second.longitude, 40, 1),
            leg(first.longitude, second.longitude, 100, 2),
            leg(second.longitude, first.longitude, 100, 2),
            leg(first.longitude, destination.longitude, 50, 1),
            leg(second.longitude, destination.longitude, 500, 7),
            leg(start.longitude, destination.longitude, 70, 1)
        )
        val plan = engine.planRouteWithWalkMatrix(start, listOf(task(first), task(second)),
            mapOf(1L to first, 2L to second), destination, matrix, at(12, 0))
        assertTrue(plan.isAllFeasible)
        assertEquals(listOf(2L, 1L), plan.stops.map { it.task.id })
        assertEquals(190, plan.totalDistanceMeters)
        assertEquals(50, plan.finalLegMeters)
    }

    @Test
    fun sevenEightAndNineStopRoutesDoNotPutAnUrgentStopLast() {
        val now = at(12, 0)
        for (count in 7L..9L) {
            val ordinary = (1L until count).map { place(it, start.longitude) }
            val urgent = place(count, 118.301)
            val destination = place(count + 1, 118.3015)
            val plan = engine.planRoute(start,
                ordinary.map { task(it) } + task(urgent, deadline = now + 6 * MINUTE),
                (ordinary + urgent).associateBy { it.id }, destination, now)
            assertTrue("$count stops", plan.isAllFeasible)
            assertEquals(count, plan.stops.first().task.id)
            assertEquals(count.toInt(), plan.stops.size)
            assertSame(destination, plan.destination)
            assertTrue(plan.finalLegMeters > 0)
            assertEquals(plan.totalDistanceMeters, plan.stops.sumOf { it.legDistanceMeters } + plan.finalLegMeters)
        }
    }

    @Test
    fun feasibilityChecksFinishingRatherThanMereArrival() {
        val nearClosing = place(1, start.longitude, closeHour = 13)
        val closesAt13 = engine.planRoute(start, listOf(task(nearClosing)), mapOf(1L to nearClosing),
            nowMillis = at(12, 58))
        assertFalse(closesAt13.isAllFeasible)
        assertTrue(closesAt13.stops.single().closeWarning.orEmpty().contains("13:00 关门前办完"))

        val now = at(12, 58)
        val noClosing = nearClosing.copy(closeHour = null)
        val deadlinePlan = engine.planRoute(start,
            listOf(task(noClosing, deadline = now + 2 * MINUTE)), mapOf(1L to noClosing), nowMillis = now)
        assertFalse(deadlinePlan.isAllFeasible)
        assertTrue(deadlinePlan.stops.single().closeWarning.orEmpty().contains("超过截止 2 分钟"))

        val exactlyAtBoundary = engine.planRoute(start,
            listOf(task(nearClosing, deadline = at(13, 0))), mapOf(1L to nearClosing), nowMillis = at(12, 56))
        assertTrue(exactlyAtBoundary.isAllFeasible)
    }

    @Test
    fun midnightClosingIsEndOfDayAndNextDayArrivalWrapsTheClock() {
        val midnight = place(1, start.longitude, closeHour = 0)
        assertTrue(engine.planRoute(start, listOf(task(midnight)), mapOf(1L to midnight),
            nowMillis = at(12, 0)).isAllFeasible)
        assertFalse(engine.planRoute(start, listOf(task(midnight)), mapOf(1L to midnight),
            nowMillis = at(23, 58)).isAllFeasible)

        val further = place(2, 118.31, closeHour = 0)
        val crossMidnight = engine.planRouteWithWalkMatrix(start,
            listOf(task(further)), mapOf(2L to further),
            walkMatrix = mapOf(leg(start.longitude, further.longitude, 750, 10)),
            nowMillis = at(23, 55))
        assertEquals(5, crossMidnight.stops.single().arrivalMinuteOfDay)
        assertFalse(crossMidnight.isAllFeasible)
    }

    @Test
    fun noWalkingIsNotClaimedAsAmapAndDoesNotSpoilOtherRoadLegs() {
        val same = place(1, start.longitude)
        val destination = place(2, 118.301)
        val offline = engine.planRoute(start, listOf(task(same)), mapOf(1L to same), same, at(12, 0))
        assertEquals(0, offline.totalDistanceMeters)
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, offline.distanceSource)
        assertTrue(offline.routeLegs.none { it.isRoadNetwork })
        val sameDestination = engine.planRoute(start, emptyList(), emptyMap(), same, at(12, 0))
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, sameDestination.distanceSource)

        val online = engine.planRouteWithWalkMatrix(start, listOf(task(same)), mapOf(1L to same),
            destination, mapOf(leg(start.longitude, destination.longitude, 100, 2)), at(12, 0))
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, online.distanceSource)
        assertEquals(listOf(false, true), online.routeLegs.map { it.isRoadNetwork })
    }

    private fun at(hour: Int, minute: Int): Long =
        LocalDate.of(2026, 12, 16).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun place(id: Long, longitude: Double, closeHour: Int? = null) =
        PlaceEntity(id = id, name = "地点$id", latitude = start.latitude, longitude = longitude, closeHour = closeHour)

    private fun task(place: PlaceEntity, deadline: Long? = null) =
        TaskEntity(id = place.id, title = place.name, placeId = place.id, deadlineMillis = deadline)

    private fun leg(from: Double, to: Double, meters: Int, minutes: Int): Pair<String, WalkLegMetrics> =
        RouteDetourEngine.legKey(start.latitude, from, start.latitude, to) to WalkLegMetrics(meters, minutes)

    companion object {
        private const val MINUTE = 60_000L
    }
}
