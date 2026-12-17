package com.geomind.app

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.ui.candidateSummary
import com.geomind.app.viewmodel.advanceReview
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DeviceImportRegressionTest {
    private fun at(day: Int, hour: Int) = LocalDateTime.of(2030, 1, day, hour, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val sent = at(2, 8)
    private val task = TaskEntity(id = 9, title = "大物实验课", sourceTimestampMillis = sent - 1,
        deadlineMillis = at(3, 10))
    private val parser = LocalTaskParser()
    private val change = "明天上午10点的大物实验课改到实验楼B301，记得带纸质预习报告"
    private fun parse(text: String, reference: Long? = sent, tasks: List<TaskEntity> = emptyList()) =
        parser.parse(text, "导入", reference, tasks, emptyList())

    @Test fun changingPlaceKeepsTheOriginalTimeAndRequirements() {
        for (reference in listOf(sent, null)) {
            val item = parse(change, reference).single()
            val linked = parser.selectCandidate(item, task, emptyList())
            assertEquals(linked.toString(), ProposalAction.UPDATE, linked.action)
            assertEquals("实验楼B301", linked.patch.placeKeyword)
            assertNull(linked.patch.deadlineMillis)
            val updated = TaskUpdateEngine.applyProposalUpdate(task, linked, emptyList(), sent).updatedTask
            assertEquals(task.deadlineMillis, updated.deadlineMillis)
            assertTrue(updated.detail.contains("纸质预习报告"))
            assertNull(updated.remindAtMillis)
        }
    }

    @Test fun withoutASendingDayOnlyExplicitSelectionMayResolveTheOriginalLesson() {
        val raw = parse(change, null, listOf(task)).single()
        assertEquals(ProposalAction.NEEDS_REVIEW, raw.action)
        val selected = parser.selectCandidate(raw, task, emptyList())
        assertEquals(ProposalAction.UPDATE, selected.action)
        assertTrue(selected.timeUncertain)
        assertNull(selected.patch.deadlineMillis)
        val rescheduled = parse("大物实验课改到明天下午4点在实验楼B301", null).single()
        assertTrue(parser.selectCandidate(rescheduled, task, emptyList()).canChooseDeadline)
    }

    @Test fun mismatchingOriginalTimeAndStaleMessagesStayBlocked() {
        for (reference in listOf(sent, null)) {
            val item = parse(change, reference).single()
            val wrong = parser.selectCandidate(item, task.copy(deadlineMillis = at(3, 16)), emptyList())
            assertEquals(wrong.toString(), ProposalAction.NEEDS_REVIEW, wrong.action)
        }
        val item = parse(change).single()
        val stale = parser.selectCandidate(item, task.copy(sourceTimestampMillis = sent + 1), emptyList())
        assertEquals(ProposalAction.STALE_SOURCE, stale.action)
    }

    @Test fun timeAndVerbAreNotPartOfTheRoom() {
        val item = parse("明天上午10点在三教204上大物实验课").single()
        assertEquals("三教204", item.patch.placeKeyword)
        assertEquals("大物实验课", item.patch.title)
        assertEquals(at(3, 10), item.patch.deadlineMillis)
    }

    @Test fun explicitCreateFallbackRetainsFieldsAndAllowsTimeCorrection() {
        val item = parse("大物实验课改到实验楼B301").single()
        assertTrue(item.toString(), item.canStartNew)
        assertEquals("大物实验课", item.suggestedTitle())
        val created = item.startNew(item.suggestedTitle()!!).withReviewedDeadline(at(3, 10))
        assertEquals(ProposalAction.CREATE, created.action)
        assertEquals("实验楼B301", created.patch.placeKeyword)
        assertEquals(task.deadlineMillis, created.patch.deadlineMillis)
        assertFalse(created.timeUncertain)
    }

    @Test fun mixedClausesDoNotBorrowTimeOrPlace() {
        val items = parse("大物实验课改到B301；顺便通知下周一下午4点在图书馆报告厅开创新创业宣讲会")
        assertEquals(items.toString(), 2, items.size)
        val linked = parser.selectCandidate(items.first(), task, emptyList())
        assertEquals(ProposalAction.UPDATE, linked.action)
        assertEquals("B301", linked.patch.placeKeyword)
        assertNull(linked.patch.deadlineMillis)
        val next = items.last()
        assertEquals(next.toString(), ProposalAction.CREATE, next.action)
        assertEquals("图书馆报告厅", next.patch.placeKeyword)
        assertEquals("创新创业宣讲会", next.patch.title)
        assertEquals(at(7, 16), next.patch.deadlineMillis)
        assertEquals(sent, next.referenceTimestampMillis)
    }

    @Test fun multipleNewItemsHaveIndependentFields() {
        val items = parse("明天上午10点在三教204上大物实验课；下周一下午4点在图书馆报告厅开创新创业宣讲会")
        assertEquals(listOf("三教204", "图书馆报告厅"), items.map { it.patch.placeKeyword })
        assertEquals(listOf(at(3, 10), at(7, 16)), items.map { it.patch.deadlineMillis })
        assertTrue(items.all { it.action == ProposalAction.CREATE && it.referenceTimestampMillis == sent })
    }

    @Test fun partialImportRequiresExplicitLinkOrNewTask() {
        val defense = task.copy(title = "软件工程课程答辩")
        val item = importCompletion("地点在学武楼B203，每组记得携带纸质报告", "测试", sent, sent,
            listOf(defense, task.copy(id = 10, placeKeyword = "三教"), task.copy(id = 11, isCompleted = true)))!!
        assertNull(item.targetTask)
        assertEquals(listOf(defense), item.candidates)
        assertTrue(item.canStartNew)
        val linked = parser.selectCandidate(item, defense, emptyList())
        assertEquals(ProposalAction.UPDATE, linked.action)
        assertEquals("学武楼B203", linked.patch.placeKeyword)
        assertTrue(linked.patch.detailAppend.orEmpty().contains("纸质报告"))
        assertEquals(ProposalAction.CREATE, item.startNew("新答辩").action)
    }

    @Test fun reviewingFirstItemDoesNotConsumeTheSecondOrNewArrivals() {
        val queue = parse("明天下午3点在体育场体测补测；【菜鸟驿站】请凭取件码1-2-345到菜鸟驿站取件")
            .map { it.copy(importSessionId = "one") }
        assertEquals(queue.toString(), 2, queue.size)
        val first = queue.first()
        val corrected = first.withReviewedDeadline(at(3, 16))
        val more = parse("明天下午三点进行软件工程课程答辩").single()
        val current = (queue + more).advanceReview(first, corrected)
        assertEquals(listOf(queue[1], more), current.advanceReview(corrected))
        assertEquals(listOf(queue[1], more), current.advanceReview(corrected).advanceReview(first))
    }

    @Test fun noTimestampShowsRecognizedFieldsAndLetsUserAcceptInferredDate() {
        val relative = parse("明天下午三点进行软件工程课程答辩", null).single()
        assertEquals("软件工程课程答辩", relative.patch.title)
        assertTrue(relative.canChooseDeadline)
        assertNull(relative.patch.deadlineMillis)
        val notice = parse("12月25日晚上7点半在图书馆报告厅开创新创业宣讲会", null).single()
        assertTrue(notice.toString(), notice.canChooseDeadline)
        assertEquals("图书馆报告厅", notice.patch.placeKeyword)
        val reviewed = notice.withReviewedDeadline(requireNotNull(notice.patch.deadlineMillis))
        assertEquals(ProposalAction.CREATE, reviewed.action)
        assertEquals(notice.patch, reviewed.patch)
    }

    @Test fun notesAndEmptyFieldsAreNotRepeated() {
        assertEquals("必带/要求：纸质预习报告和学生证",
            mergedRequirements("必带/要求：纸质预习报告和学生证", "必带纸质预习报告和学生证"))
        assertEquals("大物实验课 · 10:00", candidateSummary(task) { "10:00" })
    }
}
