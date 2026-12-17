package com.geomind.app

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class OccurrenceSafetyTest {
    private val parser = LocalTaskParser()
    private fun at(day: Int, hour: Int) =
        LocalDate.of(2030, 1, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at(2, 12)
    private val thursday = TaskEntity(1, "拍毕业照", deadlineMillis = at(3, 15), sourceTimestampMillis = at(2, 10))
    private val sunday = thursday.copy(id = 2, deadlineMillis = at(6, 15))
    private fun parse(text: String, vararg tasks: TaskEntity, sent: Long? = now) =
        parser.parse(text, "QQ", sent, tasks.toList(), emptyList()).single()

    @Test fun dateAndTimeAreHardConstraintsEvenForASingleCandidate() {
        val review = parse("周日毕业照取消", thursday)
        assertEquals(ProposalAction.NEEDS_REVIEW, review.action)
        assertNull(review.targetTask)
        assertTrue(review.candidates.isEmpty())
        assertNotEquals(ProposalAction.CANCEL, parser.selectCandidate(review, thursday, emptyList()).action)
        assertEquals(sunday, parse("周日毕业照取消", thursday, sunday).targetTask)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("周日14:00毕业照取消", sunday).action)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("周日毕业照取消", sunday, sent = null).action)
        assertEquals(ProposalAction.CANCEL, parse("周日毕业照取消", sunday).action)
        val change = parse("毕业照原定周日15:00改到下周一16:00", thursday)
        assertNotEquals(ProposalAction.UPDATE, change.action)
    }

    @Test fun neverReattachCancellationAfterTaskMovedOrOldNotificationRestored() {
        val pending = parse("周日毕业照取消", sunday)
        val moved = sunday.copy(version = 2, deadlineMillis = thursday.deadlineMillis)
        assertEquals(ProposalAction.NEEDS_REVIEW, TaskUpdateEngine.reviewProposal(pending, moved).action)
        val cancelled = TaskUpdateEngine.applyProposalUpdate(sunday, pending, emptyList(), now).updatedTask
        assertEquals(now, cancelled.cancelledAtMillis)
        val earlier = "毕业照周日下午三点"
        val queued = parse(earlier, sent = at(2, 11))
        assertEquals(ProposalAction.CREATE, queued.action)
        assertEquals(ProposalAction.STALE_SOURCE, parse(earlier, cancelled, sent = at(2, 11)).action)
        val recheck = parser.recheckCampusCreation(queued, listOf(cancelled), emptyList())
        assertEquals(ProposalAction.STALE_SOURCE, recheck?.action)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse(earlier, cancelled, sent = at(2, 13)).action)
        assertEquals(ProposalAction.CREATE, parse("毕业照下周日下午三点", cancelled).action)
        assertNull(TaskUpdateEngine.toggleCompletion(cancelled, now + 1).updatedTask.cancelledAtMillis)
    }

    @Test fun newestMatchingCancellationDeterminesReplayStatusInEitherOrder() {
        val earlier = sunday.copy(isCompleted = true, cancelledAtMillis = at(2, 10), sourceTimestampMillis = at(2, 9))
        val latest = earlier.copy(id = 3, cancelledAtMillis = at(2, 13), sourceTimestampMillis = at(2, 12))
        val text = "毕业照周日下午三点"
        for (tasks in listOf(arrayOf(earlier, latest), arrayOf(latest, earlier))) {
            assertEquals(ProposalAction.STALE_SOURCE, parse(text, *tasks, sent = at(2, 11)).action)
            assertEquals(ProposalAction.NEEDS_REVIEW, parse(text, *tasks, sent = at(2, 14)).action)
        }
    }

    @Test fun disjointSameNameSessionsRemainSeparateInBothInputOrders() {
        val first = parse("毕业照周五下午三点在思明楼大厅", sent = at(2, 10))
        val change = parse("毕业照原定下周二下午三点改到下周三下午四点", sent = at(2, 11))
        assertEquals(ProposalAction.CREATE, first.action)
        assertEquals(ProposalAction.UPDATE, change.pendingAction)
        for (batch in listOf(listOf(first, change), listOf(change, first))) {
            val result = batch.distinctProposals()
            assertEquals(batch, result)
            assertEquals(1, result.count { it.action == ProposalAction.CREATE })
            assertNull(result.single { it.pendingAction == ProposalAction.UPDATE }.patch.placeKeyword)
        }
    }
}
