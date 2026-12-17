package com.geomind.app

import com.geomind.app.data.entity.ReminderResolution
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.service.alarmPayload
import org.junit.Assert.*
import org.junit.Test

class ReminderInstanceTest {
    private val min = 60_000L
    private val at14 = 14 * 60 * min
    private val task = TaskEntity(7, "班会", deadlineMillis = at14, remindAtMillis = at14 - 30 * min,
        placeKeyword = "三教204", sourceTimestampMillis = 1L, alarmRequestCode = 9)

    @Test fun manualAlarmEditRejectsOldAndEarlyBroadcasts() {
        val now = at14 - 34 * min
        for (minutes in listOf(1, 8)) {
            val due = now + minutes * min
            val edited = TaskUpdateEngine.applyManualEdit(task, newRemindAtMillis = due,
                knownPlaces = emptyList(), nowMillis = now).updatedTask
            val oldAt = requireNotNull(task.remindAtMillis)
            assertTrue(ReminderDeliveryGuard.checkAtBroadcast(task.alarmPayload(), edited, oldAt)
                is ReminderDeliveryDecision.Drop)
            val payload = edited.alarmPayload()
            assertEquals(ReminderDeliveryDecision.Drop(ReminderDropReason.TOO_EARLY),
                ReminderDeliveryGuard.checkAtBroadcast(payload, edited, due - 1))
            assertTrue(ReminderDeliveryGuard.checkAtBroadcast(payload, edited, due)
                is ReminderDeliveryDecision.Deliver)
            assertTrue(ReminderDeliveryGuard.checkAtBroadcast(payload,
                edited.copy(reminderResolution = ReminderResolution.SUBMITTED), maxOf(oldAt, due))
                is ReminderDeliveryDecision.Drop)
        }
    }

    private fun change(task: TaskEntity, patch: TaskPatch, now: Long) =
        TaskUpdateEngine.applyProposalUpdate(task, ParsedProposalItem(ProposalAction.UPDATE, task, patch,
            evidenceQuote = "班会改到下午三点", sourceApp = "QQ", sourceTimestampMillis = 2L),
            emptyList(), now).updatedTask

    @Test fun snoozeAfterDeadlineDoesNotChangeLongTermLead() {
        val first = TaskUpdateEngine.snooze(task, at14 - 5 * min)
        val second = TaskUpdateEngine.snooze(first, at14 + min)
        val moved = change(second, TaskPatch(placeKeyword = "实验楼B301"), at14 + 2 * min)
        assertEquals(at14 + 6 * min, moved.remindAtMillis)
        assertEquals(task.remindAtMillis, moved.snoozedFromMillis)
        val rescheduled = change(moved, TaskPatch(deadlineMillis = at14 + 60 * min), at14 + 3 * min)
        assertEquals(at14 + 30 * min, rescheduled.remindAtMillis)
        assertNull(rescheduled.snoozedFromMillis)
        for (stale in listOf(task, first, second, moved)) {
            assertTrue(ReminderDeliveryGuard.evaluateForDelivery(stale.alarmPayload(), rescheduled) is ReminderDeliveryDecision.Drop)
        }
        assertTrue(ReminderDeliveryGuard.evaluateForDelivery(rescheduled.alarmPayload(), rescheduled) is ReminderDeliveryDecision.Deliver)
        val manual = TaskUpdateEngine.applyManualEdit(moved, newRemindAtMillis = at14 + 4 * min,
            knownPlaces = emptyList(), nowMillis = at14 + 2 * min).updatedTask
        assertNull(manual.snoozedFromMillis)
    }

    @Test fun submittedInstanceNeverRearmsEvenAfterClockRollbackButCanBeSnoozed() {
        val handled = task.copy(reminderResolution = ReminderResolution.SUBMITTED)
        assertEquals(ReminderWindow.INACTIVE, handled.reminderWindow(0))
        assertEquals(ReminderDeliveryDecision.Drop(ReminderDropReason.ALREADY_RESOLVED),
            ReminderDeliveryGuard.evaluateForDelivery(task.alarmPayload(), handled))
        assertTrue(ReminderDeliveryGuard.evaluate(task.alarmPayload(), handled) is ReminderDeliveryDecision.Deliver)
        val move = TaskUpdateEngine.applyManualEdit(handled, newPlaceKeyword = "B301", knownPlaces = emptyList(), nowMillis = 0)
        assertFalse(move.shouldScheduleNewAlarm)
        assertEquals(ReminderWindow.FUTURE, TaskUpdateEngine.snooze(handled, at14).reminderWindow(at14))
    }

    @Test fun delayedOrdinaryVenueChangeQueuesOnlyLatestInstanceWithinGrace() {
        val now = task.remindAtMillis!! + min
        val latest = change(task, TaskPatch(placeKeyword = "实验楼B301"), now)
        assertEquals(task.remindAtMillis, latest.remindAtMillis)
        assertEquals(ReminderWindow.CATCH_UP, latest.reminderWindow(now))
        assertTrue(ReminderDeliveryGuard.evaluateForDelivery(task.alarmPayload(), latest) is ReminderDeliveryDecision.Drop)
        val sent = mutableListOf<TaskEntity>()
        val gateway = object : AlarmGateway {
            override fun canScheduleExactAlarms() = false
            override fun scheduleExact(task: TaskEntity) = error("No exact access")
            override fun scheduleInexact(task: TaskEntity) { sent += task }
            override fun cancel(alarmRequestCode: Int, taskId: Long) {}
        }
        assertEquals(AlarmMode.ORDINARY, scheduleCurrent(latest, now, gateway, true, recoverDue = true))
        assertEquals("实验楼B301", sent.single().placeKeyword)
        assertEquals(ReminderWindow.MISSED, latest.reminderWindow(now + REMINDER_GRACE_MS))
        assertNull(scheduleCurrent(latest, now + REMINDER_GRACE_MS, gateway, true, recoverDue = true))
        assertEquals(1, sent.size)
    }
}
