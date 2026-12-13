package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.service.AmapConsentState
import com.geomind.app.service.AmapStatus
import org.junit.Assert.*
import org.junit.Test

class AmapConsentStateTest {
    @Test fun mapsWithoutConsentNeverInitializeAndOfflineRouteStillWorks() {
        val state = AmapConsentState(configured = true, consented = false)
        assertEquals(AmapStatus.NEEDS_CONSENT, state.status.value)
        assertFalse(state.initialize { error("SDK must stay off without consent") })
        assertNull(state.beginRouteRequest())

        val result = RouteDetourEngine().planRoute(
            GeoPoint("起点", 30.0, 120.0), emptyList(), emptyMap(),
            PlaceEntity(1, "下一站", latitude = 30.001, longitude = 120.0)
        )
        assertEquals(RouteDistanceSource.OFFLINE_ESTIMATE, result.distanceSource)
        assertTrue(result.totalDistanceMeters > 0)
    }

    @Test fun aLateResultStaysInvalidAfterReauthorization() {
        val state = AmapConsentState(configured = true, consented = true)
        assertTrue(state.initialize { true })
        val oldRequest = requireNotNull(state.beginRouteRequest())
        assertTrue(state.acceptsRouteResult(oldRequest))

        state.revoke()
        assertNull(state.beginRouteRequest())
        assertFalse(state.acceptsRouteResult(oldRequest))

        assertTrue(state.approve())
        assertTrue(state.initialize { true })
        val newRequest = requireNotNull(state.beginRouteRequest())
        assertFalse(state.acceptsRouteResult(oldRequest))
        assertTrue(state.acceptsRouteResult(newRequest))
    }

    @Test fun missingKeyAndInitializationFailureDoNotEnableRequests() {
        val unconfigured = AmapConsentState(configured = false, consented = true)
        assertFalse(unconfigured.approve())
        assertFalse(unconfigured.initialize { error("SDK key is missing") })
        assertEquals(AmapStatus.UNCONFIGURED, unconfigured.status.value)
        assertNull(unconfigured.beginRouteRequest())

        val failed = AmapConsentState(configured = true, consented = true)
        assertFalse(failed.initialize { false })
        assertEquals(AmapStatus.FAILED, failed.status.value)
        assertNull(failed.beginRouteRequest())
        assertTrue(failed.approve())
        assertTrue(failed.initialize { true })
    }
}
