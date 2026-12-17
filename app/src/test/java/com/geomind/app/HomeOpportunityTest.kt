package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocationSample
import com.geomind.app.engine.PreparationKey
import com.geomind.app.engine.RouteAdvice
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.homeOpportunity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class HomeOpportunityTest {
    private val now = 1_800_000_000_000L
    private val sample = LocationSample(GeoPoint("起点", 24.6, 118.3), 500_000L, 15f)
    private val hall = PlaceEntity(id = 1, name = "学武楼", latitude = 24.6, longitude = 118.303)
    private val shop = hall.copy(id = 2, name = "打印店", longitude = 118.301)
    private val event = TaskEntity(id = 1, title = "课程答辩", placeId = hall.id, deadlineMillis = now + 17 * 60_000L)
    private val print = TaskEntity(id = 2, title = "打印答辩报告", placeId = shop.id)
    private val parcel = TaskEntity(id = 3, title = "取快递", placeId = shop.id)
    private fun home(
        target: TaskEntity = event,
        errands: List<TaskEntity> = listOf(print, parcel),
        fix: LocationSample? = sample,
        authorized: Boolean = true,
        selected: PreparationKey? = null
    ) = RouteDetourEngine().homeOpportunity(listOf(target) + errands, listOf(hall, shop),
        fix, authorized, now, 500_000L, selected)

    @Test fun hidesWithoutTrustedLocation() {
        assertNull(home(fix = null))
        assertNull(home(authorized = false))
        assertNull(home(fix = sample.copy(elapsedMillis = 379_999L)))
        assertNull(home(fix = sample.copy(elapsedMillis = 500_001L)))
        assertNull(home(fix = sample.copy(accuracyMeters = 51f)))
        assertNull(home(fix = sample.copy(accuracyMeters = 0f)))
        assertNotNull(home(fix = sample.copy(accuracyMeters = 50f)))
    }

    @Test fun requiresUnambiguousUpcomingArrival() {
        assertNull(home(event.copy(deadlineMillis = null, remindAtMillis = now + 60_000L)))
        assertNull(home(event.copy(deadlineMillis = now)))
        assertNull(home(event.copy(deadlineMillis = now + 7_200_001L)))
        assertNotNull(home(event.copy(deadlineMillis = now + 7_200_000L)))
        assertNull(home(event.copy(placeId = null)))
        assertNull(home(event.copy(isCompleted = true)))
        assertNull(home(errands = listOf(parcel, event.copy(id = 7))))
        assertNull(home(errands = listOf(parcel, event.copy(id = 7, placeId = null, deadlineMillis = now + 60_000L))))
    }

    @Test fun skipsRemoteDeadlinesAndNonErrands() {
        assertNull(home(event.copy(title = "线上答辩")))
        assertNull(home(event.copy(detail = "腾讯会议")))
        assertNull(home(event.copy(title = "提交答辩报告", category = TaskCategory.STUDY)))
        assertNull(home(errands = emptyList()))
        assertNull(home(errands = listOf(print.copy(isCompleted = true), parcel.copy(cancelledAtMillis = now))))
        assertNull(home(errands = listOf(print.copy(placeId = null), parcel.copy(title = "看书"))))
    }

    @Test fun confirmationIsBoundToBothVersionsAndCanBeCleared() {
        val initial = requireNotNull(home())
        assertEquals(parcel, initial.decision.via?.plan?.stops?.single()?.task)
        val key = initial.keyFor(print)
        val confirmed = requireNotNull(home(selected = key))
        assertEquals(RouteAdvice.DO_REQUIRED, confirmed.decision.advice)
        assertEquals(print, confirmed.decision.via?.plan?.stops?.single()?.task)
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, confirmed.decision.via?.plan?.distanceSource)
        assertNull(home(event.copy(version = 2), selected = key)?.selected)
        assertNull(home(errands = listOf(print.copy(version = 2), parcel), selected = key)?.selected)
        assertEquals(RouteAdvice.DO_OPTIONAL, home(selected = null)?.decision?.advice)
    }

    @Test fun distinguishesBlockedPreparationAndDirectLateFromOptionalDetour() {
        val key = requireNotNull(home()).keyFor(print)
        val soon = event.copy(deadlineMillis = now + 14 * 60_000L)
        assertEquals(RouteAdvice.REQUIRED_BLOCKED, home(soon, selected = key)?.decision?.advice)
        assertNull(home(soon, errands = listOf(print)))
        assertEquals(RouteAdvice.DIRECT_LATE, home(event.copy(deadlineMillis = now + 60_000L))?.decision?.advice)
        assertEquals(RouteAdvice.DO_BOTH, home(event.copy(deadlineMillis = now + 30 * 60_000L),
            selected = key)?.decision?.advice)
    }
}
