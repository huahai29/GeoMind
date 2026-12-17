package com.geomind.app

import com.geomind.app.data.entity.*
import com.geomind.app.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class LifecycleRoutingTest {
    private val parser = LocalTaskParser()
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2030, 1, day, hour, minute)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at(2, 11)
    private val photo = TaskEntity(id = 7, title = "拍毕业照", detail = "穿学士服", placeId = 18,
        placeKeyword = "思明楼大厅", deadlineMillis = at(2, 14), remindAtMillis = at(2, 13, 30),
        sourceTimestampMillis = now, version = 1)
    private fun parse(text: String, tasks: List<TaskEntity> = listOf(photo), time: Long? = now) =
        parser.parse(text, "QQ", time, tasks, emptyList()).single()

    @Test fun reschedulePreservesFieldsAndOffset() {
        val p = parse("因为下雨推迟到周五下午三点，地点不变")
        assertEquals(ProposalAction.UPDATE, p.action)
        val result = TaskUpdateEngine.applyProposalUpdate(photo, p, emptyList(), now)
        with(result.updatedTask) {
            assertEquals(at(4, 15), deadlineMillis)
            assertEquals(at(4, 14, 30), remindAtMillis)
            assertEquals(18L, placeId)
            assertEquals(photo.placeKeyword, placeKeyword)
            assertEquals(photo.detail, detail)
            assertEquals(2, version)
        }
        assertTrue(result.shouldCancelOldAlarm && result.shouldScheduleNewAlarm)
        val cleared = TaskUpdateEngine.applyProposalUpdate(photo,
            p.copy(patch = TaskPatch(clear = setOf(PatchField.PLACE, PatchField.DETAIL, PatchField.REMINDER_OFFSET))),
            emptyList(), now).updatedTask
        assertNull(cleared.placeId)
        assertNull(cleared.remindAtMillis)
        assertEquals("", cleared.detail)
    }

    @Test fun cancellationNeedsUnambiguousWholeTask() {
        // photo 在今天；“明天”不能命中今天的同名安排。
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("明天毕业照取消了").action)
        val cancel = parse("今天毕业照取消了")
        assertEquals(ProposalAction.CANCEL, cancel.action)
        assertTrue(TaskUpdateEngine.applyProposalUpdate(photo, cancel, emptyList(), now).shouldCancelOldAlarm)
        for (text in listOf("明天毕业照可能取消", "毕业照取消了吗？", "毕业照取消？", "毕业照不取消了，照常进行"))
            assertEquals(text, ProposalAction.NEEDS_REVIEW, parse(text).action)
        assertEquals(ProposalAction.UPDATE, parse("取消原定安排，改到周五").action)
        assertEquals(ProposalAction.UPDATE, parse("取消集合环节，拍照照常").action)
        val only = parse("毕业照取消，班会照常", listOf(photo, photo.copy(id = 8, title = "班会")))
        assertEquals(photo, only.targetTask)
        assertEquals(ProposalAction.CANCEL, only.action)
    }

    @Test fun offlineSelectionKeepsPatchAndRefusesOlderMessages() {
        val text = "推迟到周五下午三点，地点不变"
        val none = parse(text, emptyList())
        assertEquals(ProposalAction.NEEDS_REVIEW, none.action)
        assertEquals(photo, parser.selectCandidate(none, photo, emptyList()).targetTask)
        val many = parse(text, listOf(photo, photo.copy(id = 8)))
        assertEquals(2, many.candidates.size)
        val enriched = many.copy(patch = many.patch.copy(detailAppend = "带证件"), routeLayer = "L2_DEEPSEEK")
        val selected = parser.selectCandidate(enriched, photo, emptyList())
        assertEquals(at(4, 15), selected.patch.deadlineMillis)
        assertEquals("带证件", selected.patch.detailAppend)
        assertEquals(ProposalAction.STALE_SOURCE, parse(text, time = at(2, 10)).action)
    }

    @Test fun chatAndDates() = runBlocking {
        assertTrue(HybridTaskParseRouter().parse("我六点下课","QQ",now,emptyList(),emptyList()).proposals.isEmpty())
        val meeting = parse("明天晚上七点开大创项目例会", emptyList(), null)
        assertTrue(meeting.timeUncertain)
        assertEquals("大创项目例会", meeting.patch.title)
        val date = parse("12月18日晚上7点半开宣讲会", emptyList(), null)
        assertEquals(ProposalAction.NEEDS_REVIEW, date.action)
        val whenAt = java.time.Instant.ofEpochMilli(date.patch.deadlineMillis!!).atZone(ZoneId.systemDefault())
        assertEquals(listOf(12,18,19,30), listOf(whenAt.monthValue,whenAt.dayOfMonth,whenAt.hour,whenAt.minute))
        assertTrue(date.changeSummary.orEmpty().contains("年"))
        assertNull(parse("2月30日晚上7点半开宣讲会", emptyList(), null).patch.deadlineMillis)
    }

    @Test fun oldScreenshotAfterTimeAndVenueChangedCannotRecreateEvent() {
        val changed = photo.copy(version = 2, deadlineMillis = at(4, 15), placeKeyword = "图书馆")
        val old = ParsedProposalItem(ProposalAction.CREATE,
            patch = TaskPatch(title = "毕业合影", deadlineMillis = at(2, 14), placeKeyword = "思明楼大厅"),
            evidenceQuote = "周三两点毕业合影，思明楼大厅", sourceApp = "截图", sourceTimestampMillis = at(2, 10))
        val stale = ChangeIntent.reconcile(old, listOf(changed))
        assertEquals(ProposalAction.STALE_SOURCE, stale.action)
        assertEquals(TaskPatch(), stale.patch)
        val unknown = ChangeIntent.reconcile(old.copy(sourceTimestampMillis = null), listOf(changed))
        assertEquals(ProposalAction.NEEDS_REVIEW, unknown.action)
        assertEquals(listOf(changed), unknown.candidates)
        assertEquals(ProposalAction.UPDATE, unknown.pendingAction)
    }

    @Test fun sameEventAcrossSourcesDoesNotCreateAgain() {
        val text = "毕业照今天下午两点"
        val tasks = listOf(photo)
        for (source in listOf("QQ","粘贴","截图")) {
            val item = parser.parse(text, source, now, tasks, emptyList()).single()
            assertEquals(source, ProposalAction.DUPLICATE, item.action)
        }
    }
}
