package com.geomind.app

import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.WalkingRouteInputs
import com.geomind.app.engine.walkingRouteRequest
import com.geomind.app.ui.RouteCameraFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteMapRegressionTest {
    private val start = GeoPoint("规划起点", 34.245, 108.912)
    private val marker = start.copy(latitude = 34.2451)
    private val inputs = WalkingRouteInputs(start, setOf(1L), destinationId = 2L)

    @Test
    fun manualRefreshUsesLatestMarkerAndBypassesCache() {
        val automatic = walkingRouteRequest(inputs, marker, silent = true)
        assertEquals(start, automatic.inputs.start)
        assertFalse(automatic.forceRefresh)

        val manual = walkingRouteRequest(inputs, marker, silent = false)
        assertEquals(inputs.copy(start = marker), manual.inputs)
        assertTrue(manual.forceRefresh)
    }

    @Test
    fun lateResultsAreRejectedAfterRouteInputsChangeOrRequestIsInvalidated() {
        val request = walkingRouteRequest(inputs, marker, silent = true)
        assertTrue(request.acceptsResult(inputs, active = true, authorized = true))
        assertFalse(request.acceptsResult(inputs.copy(start = marker), active = true, authorized = true))
        assertFalse(request.acceptsResult(inputs.copy(selectedTaskIds = setOf(3L)), active = true, authorized = true))
        assertFalse(request.acceptsResult(inputs.copy(destinationId = null), active = true, authorized = true))
        assertFalse(request.acceptsResult(inputs, active = false, authorized = true))
        assertFalse(request.acceptsResult(inputs, active = true, authorized = false))
    }

    @Test
    fun reorderedStopsRefitOnceEvenWhenTheCoordinatesAreUnchanged() {
        val camera = RouteCameraFit()
        val first = start.copy(latitude = 34.246)
        val second = start.copy(latitude = 34.247)
        val route = linkedMapOf(0L to start, 1L to first, 2L to second)
        var fits = 0

        camera.update(route, 400, 300, 0) { fits++ }
        camera.update(route.toMap(), 400, 300, 0) { fits++ }
        assertEquals(1, fits)

        // 同一批站点换序后，连接它们的步行路径也可能改变。
        route.remove(1L)
        route[1L] = first
        camera.update(route, 400, 300, 0) { fits++ }
        camera.update(route.toMap(), 400, 300, 0) { fits++ }
        assertEquals(2, fits)
    }

    @Test
    fun overviewRefitsTheSameRouteAndStationChangesRefitAutomatically() {
        val camera = RouteCameraFit()
        val waypoints = mapOf(0L to start, 1L to start.copy(latitude = 34.246))
        var fits = 0

        camera.update(waypoints, 400, 0, 0) { fits++ }
        assertEquals(0, fits)

        camera.update(waypoints, 400, 300, 0) { fits++ }
        assertEquals(1, fits)

        camera.update(waypoints, 400, 300, 0) { fits++ }
        assertEquals(1, fits)

        camera.update(waypoints, 400, 300, 1) { fits++ }
        assertEquals(2, fits)

        camera.update(waypoints + (2L to start.copy(latitude = 34.247)), 400, 300, 1) { fits++ }
        assertEquals(3, fits)
    }
}
