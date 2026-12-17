package com.geomind.app

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.viewmodel.RouteDestination
import org.junit.Assert.*
import org.junit.Test

class RouteDestinationTest {
    @Test fun primaryDestinationFollowsTheTaskAndExcludesOnlyItFromErrands() {
        val primary = TaskEntity(id = 7, title = "答辩", placeId = 9)
        val selected = RouteDestination(9, 7)
        assertEquals(setOf(8L), selected.errands(setOf(7L, 8L)))
        assertEquals(12L, selected.resolve(listOf(primary.copy(placeId = 12)))?.placeId)
        assertNull(selected.resolve(listOf(primary.copy(isCompleted = true))))
        assertNull(selected.resolve(listOf(primary.copy(placeId = null))))
        assertNull(selected.resolve(emptyList()))
        assertEquals(RouteDestination(9), RouteDestination(9).resolve(emptyList()))
    }
}
