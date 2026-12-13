package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.engine.TaskUpdateEngine
import org.junit.Assert.*
import org.junit.Test

class TaskWriteFieldsTest {
    @Test fun manualEditCanClearLocationAndReminderAndKeepUnchangedDeadline() {
        val old = TaskEntity(1, "班会", placeId = 1, placeKeyword = "图书馆",
            deadlineMillis = 24_000L, remindAtMillis = 12_000L)
        val updated = TaskUpdateEngine.applyManualEdit(old, newPlaceKeyword = null,
            newRemindAtMillis = null, knownPlaces = emptyList(), nowMillis = 1000L)
        assertNull(updated.updatedTask.placeId)
        assertNull(updated.updatedTask.placeKeyword)
        assertNull(updated.updatedTask.remindAtMillis)
        assertEquals(old.deadlineMillis, updated.updatedTask.deadlineMillis)
        assertTrue(updated.shouldCancelOldAlarm)
    }

    @Test fun duplicatePlaceNamesRequireASelectionAndOnlySelectedPlaceIsBound() {
        val north = PlaceEntity(1, "图书馆", latitude = 31.0, longitude = 120.0)
        val south = north.copy(id = 2, latitude = 31.001)
        val places = listOf(north, south)
        assertEquals(places, TaskUpdateEngine.placeCandidates("图书馆", places))
        assertNull(TaskUpdateEngine.matchKnownPlace("图书馆", places))

        val old = TaskEntity(5, "班会", placeKeyword = "实验楼")
        val proposal = ParsedProposalItem(ProposalAction.UPDATE, old, TaskPatch(placeKeyword = "图书馆"),
            evidenceQuote = "班会改在图书馆", sourceApp = "测试", sourceTimestampMillis = null)
        val result = TaskUpdateEngine.applyProposalUpdate(old, proposal, places, 1000L, selectedPlace = south)
        assertEquals(south.id, result.updatedTask.placeId)
        assertEquals(south.name, result.updatedTask.placeKeyword)
    }
}
