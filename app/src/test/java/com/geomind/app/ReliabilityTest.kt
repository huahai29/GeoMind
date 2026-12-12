package com.geomind.app

import com.geomind.app.data.entity.*
import com.geomind.app.engine.*
import com.geomind.app.service.NotificationCaptureStore
import org.junit.Assert.*
import org.junit.Test

class ReliabilityTest {
    @Test fun privacyLockOverridesNotificationPreferences() {
        assertTrue(PrivacySettings.hideDetails(false))
        assertTrue(PrivacySettings.hideDetails(true, false))
        assertFalse(PrivacySettings.hideDetails(false, false))
    }

    @Test fun hidingDetailsAlsoProtectsExpandedNotifications() {
        val task = TaskEntity(title = "私人包裹", detail = "取件码 729145")
        val alarm = ReminderText.alarm(true, task.title, task.detail)
        val route = ReminderText.detour(true, "宿舍楼下", listOf(task), "路线细节")
        for (content in listOf(alarm, route)) {
            for (text in listOf(content.title, content.body, content.expanded)) {
                assertFalse(listOf("私人包裹", "729145", "宿舍楼下", "路线细节").any { it in text })
            }
        }
        assertTrue(ReminderText.detour(false, "驿站", listOf(task), "").expanded.contains("729145"))
        assertEquals(task.detail, ReminderText.alarm(false, task.title, task.detail).body)
    }

    @Test fun undoHasNewIdentityAndNeverRestoresStaleAlarm() {
        val task = TaskEntity(1, "会议", remindAtMillis = 5000L, alarmRequestCode = 9)
        val original = ScheduledReminderPayload(1, 1, 5000, 9)
        val completed = TaskUpdateEngine.toggleCompletion(task, 1000)
        assertTrue(completed.updatedTask.isCompleted)
        assertFalse(completed.shouldScheduleNewAlarm)
        val undo = TaskUpdateEngine.toggleCompletion(completed.updatedTask, 1500)
        assertEquals(3, undo.updatedTask.version)
        assertTrue(undo.shouldScheduleNewAlarm)
        assertTrue(ReminderDeliveryGuard.evaluate(original, undo.updatedTask) is ReminderDeliveryDecision.Drop)
        assertFalse(TaskUpdateEngine.toggleCompletion(completed.updatedTask, 5001).shouldScheduleNewAlarm)
    }

    @Test fun remindersCannotCrossTasksWithSameLowBitsOrOldVersions() {
        val first = ScheduledReminderPayload(1, 1, 1234, 42)
        val other = first.copy(taskId = 32769L)
        assertNotEquals(first.notificationTag, other.notificationTag)
        assertNotEquals(first.actionIdentity, first.copy(expectedVersion = 2).actionIdentity)
        val task = TaskEntity(id = 1, title = "开会", remindAtMillis = 1234, alarmRequestCode = 42)
        assertTrue(ReminderDeliveryGuard.evaluate(other, task) is ReminderDeliveryDecision.Drop)
    }

    @Test fun whitelistChangesRetainUnrelatedSources() {
        val sms = ParsedProposalItem(
            ProposalAction.CREATE, patch = TaskPatch(), sourceApp = "短信", evidenceQuote = "快递",
            sourceTimestampMillis = null, sourceType = SourceType.NOTIFICATION, notificationPackage = "com.android.mms"
        )
        val config = NotificationWhitelistConfig()
        assertTrue(config.allowsProposal(sms))
        assertFalse(config.allowsProposal(sms.copy(notificationPackage = "com.tencent.mobileqq")))
        val disabled = config.copy(masterListenEnabled = false)
        assertFalse(disabled.allowsProposal(sms))
        assertTrue(disabled.allowsProposal(sms.copy(sourceType = SourceType.SHARE_OCR)))
    }

    @Test fun delayedCallbacksCannotRefillClearedState() {
        val store = NotificationCaptureStore
        val generation = store.generation
        val metrics = store.metricsGeneration
        store.clearMetricsAndPending()
        store.recordMetric(generation, metrics, "test", isCompleteBody = true)
        assertTrue(store.sourceMetrics.value.isEmpty())
        store.clearMetrics()
        store.recordMetric(store.generation, metrics, "test", isCompleteBody = true)
        assertTrue(store.sourceMetrics.value.isEmpty())
    }

    @Test fun messageReplayUsesTimestampAndBoundedHistory() {
        val filter = NotificationReplayFilter(2)
        assertFalse(filter.duplicate("qq", "Aa", 100, 0))
        assertTrue(filter.duplicate("qq", "Aa", 100, 60_000))
        assertFalse(filter.duplicate("qq", "BB", 100, 60_000)) // String.hashCode 相同
        assertFalse(filter.duplicate("qq", "Aa", 101, 60_001))
        assertFalse(filter.duplicate("qq", "Aa", 100, 60_002))
        assertFalse(filter.duplicate("sms", "包裹", null, 1))
        assertTrue(filter.duplicate("sms", "包裹", null, 4999))
        assertFalse(filter.duplicate("sms", "包裹", null, 5001))
    }

    @Test fun routeCacheExpiresAndEvictsLeastRecentlyUsed() {
        var now = 0L
        val cache = WalkLegCache(2, 100) { now }
        val leg = WalkLegMetrics(100, 2)
        cache["A"] = leg
        cache["B"] = leg
        assertEquals(leg, cache["A"])
        cache["C"] = leg
        assertNull(cache["B"])
        now = 100
        assertNull(cache["A"])
        cache["A"] = leg
        cache.clear()
        assertNull(cache["A"])
    }

    @Test fun sevenStopSearchAccountsForDestinationAndDeadlines() {
        val places = (1L..7L).associateWith {
            PlaceEntity(it, "站点$it", latitude = 30.0 + it * 0.001, longitude = 120.0)
        }
        val tasks = places.keys.reversed().map { TaskEntity(it, "任务$it", placeId = it) }
        val plan = RouteDetourEngine().planRoute(
            GeoPoint("起点", 30.0, 120.0), tasks, places,
            PlaceEntity(8, "终点", latitude = 30.008, longitude = 120.0)
        )
        assertEquals(places.keys.toList(), plan.stops.map { it.place.id })
        assertTrue(plan.finalLegMeters > 0)
    }
}
