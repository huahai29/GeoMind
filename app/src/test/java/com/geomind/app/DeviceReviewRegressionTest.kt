package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.ui.lateReminder
import com.geomind.app.ui.shiftedReminder
import com.geomind.app.viewmodel.appendIncoming
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DeviceReviewRegressionTest {
    private val task = TaskEntity(id = 1, title = "课程答辩", placeId = 1,
        deadlineMillis = 6000000, remindAtMillis = 5000000)
    private val update = ParsedProposalItem(action = ProposalAction.NEEDS_REVIEW,
        candidates = listOf(task), pendingAction = ProposalAction.UPDATE,
        patch = TaskPatch(deadlineMillis = 4000000), sourceApp = "课程群",
        sourceTimestampMillis = null, evidenceQuote = "答辩提前", changeSummary = "时间调整")

    @Test fun mergedNotificationsRequirePickupCode() {
        val first = "明天下午4点体测在体育馆举行"
        val second = "【菜鸟驿站】请凭取件码1-2-345取件"
        fun clean(line: String) = OcrChatTextProcessor.cleanAndExtract(
            listOf(line), LocalDate.of(2026, 12, 12)).single().cleanedText
        assertEquals(listOf(first, second), clean(first + second).lines())
        assertEquals(first + "【菜鸟】通知", clean(first + "【菜鸟】通知"))
    }

    @Test fun incomingBatchKeepsPendingAndSkipsReplay() {
        val next = update.copy(operationId = "another", evidenceQuote = "体测改期")
        assertEquals(listOf(update, next), listOf(update).appendIncoming(listOf(update, next)))
    }

    @Test fun staleCandidatesAllowCreationExceptForWithdrawals() {
        assertFalse(update.liveChoices(listOf(task)).canStartNew)
        assertTrue(update.liveChoices(listOf(task.copy(isCompleted = true))).canStartNew)
        assertTrue(update.liveChoices(emptyList()).canStartNew)
        assertFalse(update.copy(evidenceQuote = "答辩取消").liveChoices(emptyList()).canStartNew)
    }

    @Test fun earlierDeadlinePreservesLeadOnlyForFutureAlarm() {
        assertTrue(lateReminder(4000000, task.remindAtMillis))
        assertFalse(lateReminder(5000000, task.remindAtMillis))
        assertEquals(3000000L, shiftedReminder(task, 4000000, 1))
        assertNull(shiftedReminder(task, 4000000, 3000000))
        assertNull(shiftedReminder(task.copy(remindAtMillis = null), 4000000, 1))
    }

    @Test fun destinationCanBeLateWithoutIntermediateStops() {
        val hall = PlaceEntity(id = 1, name = "学武楼", latitude = 24.6, longitude = 118.303)
        fun plan(event: TaskEntity?) = RouteDetourEngine().manualRoute(
            GeoPoint("起点", 24.6, 118.3), emptyList(), mapOf(1L to hall),
            hall, event, emptyMap(), 5999000L)
        val result = plan(task)
        assertEquals(ArrivalRisk.LATE, result.arrivalAssessment?.risk)
        assertFalse(result.isAllFeasible)
        assertTrue(result.stopsFeasible)
        assertNull(plan(null).arrivalAssessment)
    }
}
