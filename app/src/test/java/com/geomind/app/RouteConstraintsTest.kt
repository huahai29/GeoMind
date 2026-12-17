package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ArrivalRisk
import com.geomind.app.engine.ArrivalTarget
import com.geomind.app.engine.Errand
import com.geomind.app.engine.RouteAdvice
import com.geomind.app.engine.decideRoute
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

    private val depart = at(13, 0)
    private val printer = place(10, 118.301)
    private val parcel = place(11, 118.302)
    private val hall = place(12, 118.303)
    private val print = Errand(task(printer), 5, confirmedRequired = true)
    private val pickup = Errand(task(parcel), 3)
    private val roads = mapOf(
        leg(start.longitude, hall.longitude, 300, 4),
        leg(start.longitude, printer.longitude, 150, 2),
        leg(printer.longitude, hall.longitude, 225, 3),
        leg(start.longitude, parcel.longitude, 75, 1),
        leg(parcel.longitude, hall.longitude, 225, 3),
        leg(printer.longitude, parcel.longitude, 75, 1),
        leg(parcel.longitude, printer.longitude, 150, 2)
    )

    private fun decide(
        budget: Int, items: List<Errand> = listOf(print, pickup),
        reserve: Int = 2, matrix: Map<String, WalkLegMetrics> = roads
    ) = engine.decideRoute(start, ArrivalTarget(hall, depart + budget * MINUTE, reserve),
        items, listOf(printer, parcel).associateBy { it.id }, depart, matrix)

    @Test fun exactBudgetKeepsRequiredPrintEvenThoughPickupAloneIsFaster() {
        val result = decide(12)
        assertEquals(RouteAdvice.DO_REQUIRED, result.advice)
        assertEquals(4, result.direct.totalMinutes)
        val via = requireNotNull(result.via)
        assertEquals(printer, via.plan.stops.single().place)
        assertEquals(10, via.totalMinutes)
        assertEquals(6, via.extraMinutes)
        assertEquals(1, via.plan.detourMinutes)
        assertEquals(at(13, 10), via.arrivalMillis)
        assertEquals(0L, via.slackMillis)
        assertEquals(ArrivalRisk.TIGHT, via.risk)
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, via.plan.distanceSource)
    }

    @Test fun distinguishesReserveShortfallFromActualLateness() {
        val short = decide(11)
        assertEquals(RouteAdvice.REQUIRED_BLOCKED, short.advice)
        assertEquals(ArrivalRisk.TIGHT, short.via?.risk)
        assertEquals(-MINUTE, short.via?.slackMillis)
        assertEquals(ArrivalRisk.LATE, decide(9).via?.risk)
        assertEquals(RouteAdvice.DIRECT_LATE, decide(3).advice)
        assertEquals(RouteAdvice.DIRECT, decide(4, listOf(pickup)).advice)
        assertEquals(ArrivalRisk.AT_RISK, decide(17, listOf(print)).via?.risk)
        assertEquals(ArrivalRisk.COMFORTABLE, decide(22, listOf(print)).via?.risk)
    }

    @Test fun addsPickupOnlyWhenBothFitIncludingTheirOwnStayTimes() {
        val both = decide(16)
        assertEquals(RouteAdvice.DO_BOTH, both.advice)
        assertEquals(14, both.via?.totalMinutes)
        assertEquals(8, both.via?.stayMinutes)
        val urgent = pickup.copy(task = pickup.task.copy(deadlineMillis = at(13, 4)))
        assertEquals(parcel, decide(16, listOf(print, urgent)).via?.plan?.stops?.first()?.place)
        val tooEarly = print.copy(task = print.task.copy(deadlineMillis = at(13, 6)))
        assertEquals(RouteAdvice.REQUIRED_BLOCKED, decide(30, listOf(tooEarly, pickup)).advice)
    }

    @Test fun unresolvedPreparationCannotBeSilentlyDropped() {
        val missing = print.copy(task = print.task.copy(placeId = null))
        val blocked = decide(40, listOf(missing, pickup))
        assertEquals(RouteAdvice.REQUIRED_BLOCKED, blocked.advice)
        assertEquals(null, blocked.via)
        val done = print.copy(task = print.task.copy(isCompleted = true))
        assertEquals(RouteAdvice.DO_OPTIONAL, decide(12, listOf(done, pickup)).advice)
        val cancelled = pickup.copy(task = pickup.task.copy(cancelledAtMillis = depart))
        assertEquals(RouteAdvice.DIRECT, decide(12, listOf(done, cancelled)).advice)
    }

    @Test fun missingRoadLegOrDirectBaselineMarksComparisonAsEstimated() {
        for (matrix in listOf(roads - roads.keys.first(), roads - roads.keys.elementAt(1), emptyMap())) {
            val result = decide(40, listOf(print), matrix = matrix)
            assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, result.via?.plan?.distanceSource)
        }
    }

    @Test fun fastestFeasibleOrderCanBeLongerInMeters() {
        val matrix = roads + leg(printer.longitude, parcel.longitude, 500, 1) +
            leg(parcel.longitude, printer.longitude, 100, 8)
        val result = decide(16, matrix = matrix)
        assertEquals(RouteAdvice.DO_BOTH, result.advice)
        assertEquals(printer, result.via?.plan?.stops?.first()?.place)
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
