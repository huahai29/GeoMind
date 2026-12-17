package com.geomind.app

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PatchField
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.keepingOriginal
import org.junit.Assert.*
import org.junit.Test

class ProposalReviewTest {
    private val old = TaskEntity(id = 4, title = "答辩", placeId = 8, placeKeyword = "A101",
        deadlineMillis = 6_000_000, remindAtMillis = 5_000_000)
    private val proposal = ParsedProposalItem(
        action = ProposalAction.UPDATE, targetTask = old,
        patch = TaskPatch(placeKeyword = "B203", deadlineMillis = 8_000_000, detailAppend = "携带报告"),
        sourceApp = "课程群", sourceTimestampMillis = null, evidenceQuote = "答辩调整",
        changeSummary = "改到 B203"
    )

    @Test fun keepVenueWhileReschedulingRetainsBindingAndRecomputesReminder() {
        val reviewed = proposal.keepingOriginal(setOf(PatchField.PLACE))
        val result = TaskUpdateEngine.applyProposalUpdate(old, reviewed, emptyList(), 1)
        assertEquals(old.placeId, result.updatedTask.placeId)
        assertEquals(old.placeKeyword, result.updatedTask.placeKeyword)
        assertEquals(7_000_000L, result.updatedTask.remindAtMillis)
        assertFalse("B203" in result.changeSummary)
        assertEquals(proposal.operationId, reviewed.operationId)
        assertEquals("B203", proposal.patch.placeKeyword)
    }

    @Test fun keepingBothAlsoRemovesClearFlagsAndPreservesAlarm() {
        val clear = proposal.copy(patch = TaskPatch(
            clear = setOf(PatchField.PLACE, PatchField.PLACE_ID, PatchField.DEADLINE, PatchField.REMINDER_OFFSET),
            detailAppend = "携带报告"
        ))
        val kept = setOf(PatchField.PLACE, PatchField.DEADLINE)
        val reviewed = clear.keepingOriginal(kept)
        assertEquals(TaskPatch(detailAppend = "携带报告"), reviewed.patch)
        val result = TaskUpdateEngine.applyProposalUpdate(old, reviewed, emptyList(), 1).updatedTask
        assertEquals(old.remindAtMillis, result.remindAtMillis)
        assertEquals(old.deadlineMillis, result.deadlineMillis)
        assertEquals(old.placeId, result.placeId)
        assertEquals("携带报告", result.detail)
        assertEquals(TaskPatch(), clear.copy(patch = clear.patch.copy(detailAppend = null)).keepingOriginal(kept).patch)
    }
}
