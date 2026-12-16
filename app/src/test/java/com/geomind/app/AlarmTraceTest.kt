package com.geomind.app

import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.service.*
import org.junit.Assert.*
import org.junit.Test

class AlarmTraceTest {
    @Test fun timeoutOrDismissalCannotBeOverriddenByLatePlayback() = kotlinx.coroutines.runBlocking {
        val timedOut = AlarmPlaybackAttempt()
        assertEquals(AlarmPlayback.SYSTEM, timedOut.await(0))
        assertFalse(timedOut.finish(AlarmPlayback.PLAYING))
        for (first in AlarmPlayback.entries) {
            val attempt = AlarmPlaybackAttempt()
            assertTrue(attempt.finish(first))
            assertFalse(attempt.finish(AlarmPlayback.SYSTEM))
            assertEquals(first, attempt.await())
        }
    }

    @Test fun fullscreenDoesNotGateDelivery() {
        val status = AlarmCapabilities(true, false, true, true, true)
        assertTrue(status.exact && status.canPost && !status.useFullScreen)
        assertFalse(status.copy(channel = false).canPost)
        assertFalse(status.copy(notifications = false).canPost)
    }

    @Test fun missedBroadcastExcludesRevokedInstancesAndLateBroadcasts() {
        val event = ReminderTrace.from(ScheduledReminderPayload(3,1,100,4), "调度", "精确")
        assertFalse(listOf(event).missingBroadcast(99))
        assertTrue(listOf(event).missingBroadcast(101))
        assertFalse(listOf(event,event.event("操作","撤销")).missingBroadcast(101))
        assertFalse(listOf(event,event.event("广播","延迟")).missingBroadcast(101))
    }

    @Test fun snoozedAndRepeatedEditsOnlyAllowLatestVersion() {
        val task = TaskEntity(id = 3, title = "测试", version = 1, remindAtMillis = 100, alarmRequestCode = 7)
        val snoozed = task.copy(version = 2, remindAtMillis = 400, alarmRequestCode = 8)
        val latest = snoozed.copy(version = 3, remindAtMillis = 800, alarmRequestCode = 9)
        for (earlier in listOf(task, snoozed)) {
            assertTrue(ReminderDeliveryGuard.evaluate(earlier.alarmPayload(), latest) is ReminderDeliveryDecision.Drop)
            assertNotEquals(earlier.alarmPayload().actionIdentity, latest.alarmPayload().actionIdentity)
        }
        assertTrue(ReminderDeliveryGuard.evaluate(latest.alarmPayload(), latest) is ReminderDeliveryDecision.Deliver)
        assertTrue(ReminderDeliveryGuard.evaluate(latest.alarmPayload(), latest.copy(isCompleted = true)) is ReminderDeliveryDecision.Drop)
    }
}
