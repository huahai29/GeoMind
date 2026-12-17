package com.geomind.app

import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.AlarmGateway
import com.geomind.app.engine.AlarmMode
import com.geomind.app.engine.ExactPermissionRequired
import com.geomind.app.engine.scheduleCurrent
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.service.*
import com.geomind.app.ui.backgroundGuide
import org.junit.Assert.*
import org.junit.Test

class AlarmPolicyTest {
    private val task = TaskEntity(id = 10, title = "测试", version = 1, alarmRequestCode = 5, remindAtMillis = 100)
    private class Platform(var exact: Boolean = true, var revokeOnCall: Boolean = false) : AlarmGateway {
        val posted = mutableListOf<AlarmMode>()
        override fun canScheduleExactAlarms() = exact
        override fun scheduleExact(task: TaskEntity) {
            if (revokeOnCall) {
                exact = false
                throw SecurityException()
            }
            posted.add(AlarmMode.EXACT)
        }
        override fun scheduleInexact(task: TaskEntity) { posted.add(AlarmMode.ORDINARY) }
        override fun cancel(alarmRequestCode: Int, taskId: Long) = Unit
    }

    @Test fun fullScreenOffStillSchedulesExactAndUsesAudibleChannel() {
        val capability = AlarmCapabilities(true, false, true, true, true)
        val platform = Platform(capability.exact)
        assertEquals(AlarmMode.EXACT, scheduleCurrent(task, 0, platform, false))
        assertEquals(listOf(AlarmMode.EXACT), platform.posted)
        assertTrue(capability.canPost && capability.sound && !capability.useFullScreen)
        assertFalse(capability.copy(notifications = false).canPost)
        assertFalse(capability.copy(channel = false).canPost)
        assertTrue(capability.copy(sound = false).status.contains("铃声关"))
    }

    @Test fun permissionDeniedOrRevokedDoesNotSilentlyChooseInexactAndRestoresExact() {
        for (platform in listOf(Platform(false), Platform(revokeOnCall = true))) {
            assertThrows(ExactPermissionRequired::class.java) { scheduleCurrent(task, 0, platform, false) }
            assertTrue(platform.posted.isEmpty())
            platform.exact = true
            platform.revokeOnCall = false
            assertEquals(AlarmMode.EXACT, scheduleCurrent(task, 0, platform, false))
        }
        val optedIn = Platform(false)
        assertEquals(AlarmMode.ORDINARY, scheduleCurrent(task, 0, optedIn, true))
        optedIn.exact = true
        assertEquals(AlarmMode.EXACT, scheduleCurrent(task, 0, optedIn, true))
        assertEquals(listOf(AlarmMode.ORDINARY, AlarmMode.EXACT), optedIn.posted)
    }

    @Test fun staleSnoozeCompletionAndCancellationAreDistinguished() {
        val snoozed = task.copy(version = 2, alarmRequestCode = 6, remindAtMillis = 200)
        val rescheduled = snoozed.copy(version = 3, alarmRequestCode = 7, remindAtMillis = 300)
        val cancelled = rescheduled.copy(isCompleted = true, remindAtMillis = null)
        val platform = Platform()
        for (earlier in listOf(task, snoozed)) {
            fun check(current: TaskEntity?) =
                ReminderDeliveryGuard.evaluate(earlier.alarmPayload(), current).guardResult(current)
            assertEquals("旧版本拦截", check(rescheduled))
            assertEquals("已取消", check(cancelled))
            assertEquals("已完成", check(rescheduled.copy(isCompleted = true)))
            assertEquals("已删除", check(null))
        }
        assertNull(scheduleCurrent(cancelled, 0, platform, false))
        assertNull(scheduleCurrent(rescheduled, 301, platform, false))
        assertNull(scheduleCurrent(rescheduled.copy(isCompleted = true), 0, platform, false))
        assertTrue(platform.posted.isEmpty())
    }

    @Test fun failedOrPendingAlarmsAreNotMisreportedAsLostBroadcasts() {
        val denied = ReminderTrace.from(task.alarmPayload(), "调度", "未调度，待授权精确闹钟").copy(id = 1)
        val failed = denied.copy(result = "调度失败 RuntimeException", id = 2)
        val restored = denied.copy(result = AlarmMode.EXACT.label, id = 3)
        assertFalse(listOf(denied).missingBroadcast(101))
        assertFalse(listOf(failed, denied).missingBroadcast(101))
        assertTrue(listOf(restored, failed, denied).missingBroadcast(101))
        assertFalse(listOf(restored, restored.event("广播", "+1 ms")).missingBroadcast(101))
        assertFalse(listOf(restored, restored.event("操作", "撤销").copy(id = 4)).missingBroadcast(101))
    }

    @Test fun ordinaryAlarmDoesNotReportFailureAtItsEarliestTrigger() {
        val event = ReminderTrace.from(task.alarmPayload(), "调度", AlarmMode.ORDINARY.label)
        assertFalse(listOf(event).missingBroadcast(101))
        assertFalse(listOf(event).missingBroadcast(100 + 5 * 60_000L))
        assertTrue(listOf(event).missingBroadcast(101 + 60 * 60_000L))
        assertNull(listOf(event, event.event("广播", "迟发")).broadcastCheckAt())
    }

    @Test fun backgroundInstructionsCoverBrandsAndStockAndroid() {
        val groups = listOf(listOf("vivo", "iQOO"), listOf("Xiaomi", "redmi"), listOf("OPPO", "OnePlus", "realme"),
            listOf("HUAWEI", "HONOR"), listOf("Samsung"), listOf("Google", "unknown"))
        val guides = groups.map { brands -> brands.map(::backgroundGuide).distinct().single() }
        assertEquals(6, guides.distinct().size)
        assertTrue(guides.all { it.contains("①") && it.contains("②") })
    }
}
