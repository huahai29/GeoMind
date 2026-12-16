package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocationUpdate
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.WalkLegMetrics
import com.geomind.app.engine.classifyLocationUpdate
import com.geomind.app.service.AmapStatus
import com.geomind.app.service.WalkMatrixResult
import com.geomind.app.ui.routeRoadLabel
import com.geomind.app.ui.unavailableRouteMapMessage
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3A 真实步行路网（绕行围墙/校门）与离线估算降级单元测试
 */
class RouteRoadNetworkTest {

    @Test
    fun gpsUpdatesUseSeparateMarkerAndRouteThresholds() {
        val start = GeoPoint("起点", 34.2450, 108.9120)
        fun north(meters: Double) = start.copy(latitude = start.latitude + Math.toDegrees(meters / 6371000.0))

        assertEquals(LocationUpdate.REPLAN, classifyLocationUpdate(null, start, north(1.0)))
        assertEquals(LocationUpdate.IGNORE, classifyLocationUpdate(start, start, north(4.9)))
        assertEquals(LocationUpdate.MARKER_ONLY, classifyLocationUpdate(start, start, north(5.1)))
        assertEquals(LocationUpdate.MARKER_ONLY, classifyLocationUpdate(north(10.0), start, north(19.9)))
        assertEquals(LocationUpdate.REPLAN, classifyLocationUpdate(north(19.9), start, north(20.1)))
        assertEquals(LocationUpdate.IGNORE, classifyLocationUpdate(north(20.1), north(20.1), north(23.0)))
    }

    @Test
    fun testRoadNetworkMatrixOverridesCrowFliesOrderAroundCampusWall() {
        val engine = RouteDetourEngine()
        val start = GeoPoint("三教", 34.2450, 108.9120)
        // A 直线距离更近，但假设隔着校园围墙，步行需绕校门 1200m；B 直线略远但顺校门仅 250m
        val placeA = PlaceEntity(id = 1, name = "隔墙菜鸟点", latitude = 34.2453, longitude = 108.9122, closeHour = 22)
        val placeB = PlaceEntity(id = 2, name = "校门打印店", latitude = 34.2465, longitude = 108.9135, closeHour = 22)
        val dest = PlaceEntity(id = 3, name = "南区宿舍", latitude = 34.2480, longitude = 108.9150, isCommonDestination = true)

        val tA = TaskEntity(id = 101, title = "取快递", placeId = 1, placeKeyword = placeA.name)
        val tB = TaskEntity(id = 102, title = "打印报告", placeId = 2, placeKeyword = placeB.name)
        val placeMap = mapOf(1L to placeA, 2L to placeB, 3L to dest)

        val noon = LocalDate.of(2026, 12, 16).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // 1. 纯离线直线估算时，认为先去直线更近的 A
        val offlinePlan = engine.planRoute(start, listOf(tA, tB), placeMap, dest, noon)
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, offlinePlan.distanceSource)
        assertEquals("隔墙菜鸟点", offlinePlan.stops.first().place.name)

        // 2. 注入高德步行路网矩阵（考虑围墙绕行）：start->B->A->dest 总长 700m 远短于 start->A->B->dest 1800m
        val matrix = mapOf(
            RouteDetourEngine.legKey(start.latitude, start.longitude, dest.latitude, dest.longitude) to
                WalkLegMetrics(distanceMeters = 500, durationMinutes = 7, isRoadNetwork = true),
            RouteDetourEngine.legKey(start.latitude, start.longitude, placeA.latitude, placeA.longitude) to
                WalkLegMetrics(distanceMeters = 1200, durationMinutes = 16, isRoadNetwork = true),
            RouteDetourEngine.legKey(start.latitude, start.longitude, placeB.latitude, placeB.longitude) to
                WalkLegMetrics(
                    distanceMeters = 250,
                    durationMinutes = 3,
                    polylinePoints = listOf(start, GeoPoint("校门", 34.2458, 108.9128), GeoPoint(placeB.name, placeB.latitude, placeB.longitude)),
                    isRoadNetwork = true
                ),
            RouteDetourEngine.legKey(placeB.latitude, placeB.longitude, placeA.latitude, placeA.longitude) to
                WalkLegMetrics(
                    distanceMeters = 200,
                    durationMinutes = 3,
                    polylinePoints = listOf(GeoPoint(placeB.name, placeB.latitude, placeB.longitude), GeoPoint(placeA.name, placeA.latitude, placeA.longitude)),
                    isRoadNetwork = true
                ),
            RouteDetourEngine.legKey(placeA.latitude, placeA.longitude, placeB.latitude, placeB.longitude) to
                WalkLegMetrics(distanceMeters = 300, durationMinutes = 4, isRoadNetwork = true),
            RouteDetourEngine.legKey(placeA.latitude, placeA.longitude, dest.latitude, dest.longitude) to
                WalkLegMetrics(
                    distanceMeters = 250,
                    durationMinutes = 3,
                    polylinePoints = listOf(GeoPoint(placeA.name, placeA.latitude, placeA.longitude), GeoPoint(dest.name, dest.latitude, dest.longitude)),
                    isRoadNetwork = true
                ),
            RouteDetourEngine.legKey(placeB.latitude, placeB.longitude, dest.latitude, dest.longitude) to
                WalkLegMetrics(distanceMeters = 300, durationMinutes = 4, isRoadNetwork = true)
        )

        val roadNetPlan = engine.planRouteWithWalkMatrix(start, listOf(tA, tB), placeMap, dest, matrix, noon)
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, roadNetPlan.distanceSource)
        assertEquals("校门打印店", roadNetPlan.stops[0].place.name)
        assertEquals("隔墙菜鸟点", roadNetPlan.stops[1].place.name)
        assertEquals(700, roadNetPlan.totalDistanceMeters)
        assertEquals(9, roadNetPlan.totalWalkMinutes)
        assertEquals(2, roadNetPlan.detourMinutes)
        assertTrue(roadNetPlan.routePolyline.size >= 4)
    }

    @Test
    fun testPartialMissingWalkLegHonestFallbackToOfflineEstimate() {
        val engine = RouteDetourEngine()
        val start = GeoPoint("三教", 34.2450, 108.9120)
        val placeA = PlaceEntity(id = 1, name = "打印店", latitude = 34.2459, longitude = 108.9136)
        val dest = PlaceEntity(id = 2, name = "南区宿舍", latitude = 34.2485, longitude = 108.9162)
        val tA = TaskEntity(id = 101, title = "打印", placeId = 1, placeKeyword = placeA.name)

        // 只提供 start->A，缺少 A->dest 与 start->dest -> 必须诚实标注 OFFLINE_ESTIMATE
        val partialMatrix = mapOf(
            RouteDetourEngine.legKey(start.latitude, start.longitude, placeA.latitude, placeA.longitude) to
                WalkLegMetrics(distanceMeters = 180, durationMinutes = 2, isRoadNetwork = true)
        )
        val plan = engine.planRouteWithWalkMatrix(start, listOf(tA), mapOf(1L to placeA, 2L to dest), dest, partialMatrix)
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, plan.distanceSource)
        assertEquals(180, plan.stops.first().legDistanceMeters)
        assertEquals(listOf(true, false), plan.routeLegs.map { it.isRoadNetwork })
        assertEquals("实线步行 · 虚线估算", routeRoadLabel(plan, refreshing = false))
        assertEquals("高德步行路网计算中...", routeRoadLabel(plan, refreshing = true))
    }

    @Test
    fun largerRouteUsesTheSameStopOrderWhenOnlyThatOrderWasQueried() {
        val engine = RouteDetourEngine()
        val start = GeoPoint("起点", 34.245, 108.912)
        val places = (1L..5L).map { id ->
            PlaceEntity(id = id, name = "地点$id", latitude = 34.245, longitude = 108.912 + id * 0.001)
        }
        val placeMap = places.associateBy { it.id }
        val tasks = places.map { TaskEntity(id = it.id, title = it.name, placeId = it.id) }.reversed()
        val expected = engine.planRoute(start, tasks, placeMap).stops.map { it.place }
        val points = listOf(start) + expected.map { GeoPoint(it.name, it.latitude, it.longitude) }
        val matrix = points.zipWithNext { from, to ->
            RouteDetourEngine.legKey(from.latitude, from.longitude, to.latitude, to.longitude) to
                WalkLegMetrics(3_000, 40, listOf(from, to))
        }.toMap()

        val online = engine.planRouteWithWalkMatrix(start, tasks, placeMap, walkMatrix = matrix)

        assertEquals(expected, online.stops.map { it.place })
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, online.distanceSource)
        assertEquals(5, online.routeLegs.size)
    }

    @Test
    fun routeFailureIncludesTheSigningErrorCode() {
        val result = WalkMatrixResult(emptyMap(), 1, setOf(1008))
        assertTrue(result.failureHint().orEmpty().contains("SHA-1"))
        assertTrue(result.failureHint().orEmpty().contains("1008"))
    }

    @Test
    fun networkErrorWithReadyBasemapFallsBackToEstimateWithoutHidingMap() {
        val start = GeoPoint("起点", 34.245, 108.912)
        val destination = PlaceEntity(id = 1, name = "终点", latitude = 34.246, longitude = 108.912)
        val failed = WalkMatrixResult(emptyMap(), 1, setOf(1802))
        val plan = RouteDetourEngine().planRouteWithWalkMatrix(
            start, emptyList(), mapOf(1L to destination), destination, failed.legs
        )

        val roadLabel = routeRoadLabel(plan, refreshing = false)
        assertEquals("⚠ 离线直线估算", roadLabel)
        assertTrue(failed.failureHint().orEmpty().contains("网络异常"))
        assertTrue(plan.totalDistanceMeters > 0)
        assertNull(unavailableRouteMapMessage(AmapStatus.READY, roadLabel))
    }

    @Test
    fun readyBasemapStaysAvailableWhenNoWalkingRoadExists() {
        val start = GeoPoint("起点", 34.245, 108.912)
        val destination = PlaceEntity(id = 1, name = "终点", latitude = 34.246, longitude = 108.912)
        val noRoad = WalkMatrixResult(emptyMap(), 1, setOf(3001))
        val plan = RouteDetourEngine().planRouteWithWalkMatrix(
            start, emptyList(), mapOf(1L to destination), destination, noRoad.legs
        )

        val roadLabel = routeRoadLabel(plan, refreshing = false)
        assertEquals("⚠ 离线直线估算", roadLabel)
        assertTrue(noRoad.failureHint().orEmpty().contains("无可用步行道路"))
        assertNull(unavailableRouteMapMessage(AmapStatus.READY, roadLabel))
    }

    @Test
    fun missingConfigurationAndFailedInitializationShowBasemapAndRoadStatuses() {
        val roadLabel = "⚠ 离线直线估算"
        for (status in listOf(AmapStatus.UNCONFIGURED, AmapStatus.FAILED)) {
            assertEquals("${status.message}\n路网 · $roadLabel", unavailableRouteMapMessage(status, roadLabel))
        }
    }
}
