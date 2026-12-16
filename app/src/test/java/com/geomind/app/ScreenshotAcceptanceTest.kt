package com.geomind.app

import com.geomind.app.data.entity.*
import com.geomind.app.engine.*
import com.geomind.app.service.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReminderAndImportRegressionTest {
    private val now = LocalDate.of(2030, 1, 2).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val orig = TaskEntity(id = 7, title = "班会", placeId = 5, placeKeyword = "三教204", remindAtMillis = now + 240_000, alarmRequestCode = 54)

    @Test fun movingFourMinuteAlarmToOneMinuteRejectsOldBroadcast() {
        val edit = TaskUpdateEngine.applyManualEdit(orig, newRemindAtMillis = now + 60_000, knownPlaces = emptyList(), nowMillis = now)
        val next = edit.updatedTask
        assertTrue(edit.shouldCancelOldAlarm && edit.shouldScheduleNewAlarm)
        assertEquals(now + 60_000, next.remindAtMillis)
        assertTrue(ReminderDeliveryGuard.evaluate(orig.alarmPayload(), next) is ReminderDeliveryDecision.Drop)
        assertTrue(ReminderDeliveryGuard.evaluate(next.alarmPayload(), next) is ReminderDeliveryDecision.Deliver)
    }

    @Test fun venueEditUsesLatestNameAndDropsCompletedOrDeletedTask() {
        val next = TaskUpdateEngine.applyManualEdit(orig, newPlaceKeyword = "实验楼B301", knownPlaces = emptyList(), nowMillis = now).updatedTask
        assertNull(next.placeId)
        assertEquals(orig.remindAtMillis, next.remindAtMillis)
        val delivery = ReminderDeliveryGuard.evaluate(next.alarmPayload(), next) as ReminderDeliveryDecision.Deliver
        assertTrue(delivery.detail.contains("实验楼B301") && !delivery.detail.contains("三教204"))
        assertTrue(ReminderDeliveryGuard.evaluate(next.alarmPayload(), next.copy(isCompleted = true)) is ReminderDeliveryDecision.Drop)
        assertTrue(ReminderDeliveryGuard.evaluate(next.alarmPayload(), null) is ReminderDeliveryDecision.Drop)
    }

    @Test fun onlyAllowedQqTitleReadsBody() {
        val cfg = NotificationWhitelistConfig(enabledAppIds = setOf("qq")).withAppConversations("qq", setOf(FollowedConversation("测试一群", ConversationMatch.EXACT)))
        val guard = CaptureGuard()
        val bodies = listOf("测试一群", "测试二群").mapNotNull { title ->
            guard.read(CaptureMetadata("com.tencent.mobileqq", false), title, cfg, {}) { title }
        }
        assertEquals(listOf("测试一群"), bodies)
        assertEquals(1, guard.counts.value.reads)
    }

    @Test fun cancellationBlocksOldAndQueuedImportsButAllowsNextWeek() {
        val parser = LocalTaskParser()
        val raw = "毕业照周日下午三点"
        fun parse(text: String, time: Long, tasks: List<TaskEntity>) = parser.parse(text, "QQ", time, tasks, emptyList()).single()
        val event = parse(raw, now - 60_000, emptyList())
        assertEquals(ProposalAction.CREATE, event.action)
        val task = TaskEntity(id = 8, title = event.patch.title!!, deadlineMillis = event.patch.deadlineMillis, sourceTimestampMillis = now - 60_000, sourceQuote = raw)
        val cancel = parse("周日毕业照取消", now, listOf(task))
        assertEquals(ProposalAction.CANCEL, cancel.action)
        val done = TaskUpdateEngine.applyProposalUpdate(task, cancel, emptyList(), now).updatedTask
        assertTrue(done.isCompleted)
        val history = listOf(done)
        val replay = parse(raw, now - 60_000, history)
        assertEquals(ProposalAction.STALE_SOURCE, replay.action)
        assertEquals(ProposalAction.STALE_SOURCE, parser.recheckCampusCreation(event, history, emptyList())?.action)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse(raw, now + 60_000, history).action)
        assertEquals(ProposalAction.CREATE, parse("毕业照下周日下午三点", now + 60_000, history).action)
        assertNull(TaskUpdateEngine.toggleCompletion(done, now + 60_000).updatedTask.cancelledAtMillis)
    }
}
