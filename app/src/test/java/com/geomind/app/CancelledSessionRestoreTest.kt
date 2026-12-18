package com.geomind.app

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import org.junit.Assert.*
import org.junit.Test

class CancelledSessionRestoreTest {
    private val now = 1_800_000_000_000L
    private val text = "天气预报有变化，比赛恢复正常举行，时间地点不变。"
    private val cancelled = TaskEntity(id = 42, title = "班级篮球比赛", detail = "", category = TaskCategory.LIFE,
        isCompleted = true, cancelledAtMillis = now - 700, sourceTimestampMillis = now - 1000,
        deadlineMillis = now + 60_000, placeKeyword = "南区篮球场", version = 2, remindAtMillis = now + 10_000)
    private fun cancellation(key: String = "group-A", sentAt: Long? = now - 1000) = ParsedProposalItem(
        action = ProposalAction.CANCEL, patch = TaskPatch(), evidenceQuote = "由于天气原因，明天的篮球比赛取消。",
        sourceApp = "不是身份凭据的备注", sourceTimestampMillis = sentAt, sourceType = SourceType.NOTIFICATION,
        notificationPackage = "example.chat", notificationConversationKey = key
    )
    private fun ConversationCompletion.resolveRestoration(item: ParsedProposalItem, pkg: String, key: String, tasks: List<TaskEntity>, at: Long) =
        resolve(item.copy(sourceType = SourceType.NOTIFICATION, notificationPackage = pkg, notificationConversationKey = key), tasks, at)

    private fun notice() = requireNotNull(CancelledSessionRestore.notice(text, "备注", now))

    @Test fun explicitRestoreDoesNotBecomeCreation() {
        assertEquals(ProposalAction.NEEDS_REVIEW, notice().action)
        assertNull(notice().targetTask)
        assertFalse(notice().canChooseDeadline)
        assertNull(CancelledSessionRestore.notice("比赛恢复正常举行。明晚请提交实验报告。", "备注", now))
        assertNull(CancelledSessionRestore.notice("比赛恢复正常举行，明晚请提交实验报告。", "备注", now))
        assertNull(CancelledSessionRestore.notice("明晚请提交实验报告，比赛恢复正常举行。", "备注", now))
        listOf("网络恢复正常", "比赛尚未恢复正常举行", "比赛是否恢复正常举行？", "如果明天比赛恢复正常举行，请通知我").forEach {
            assertNull(it, CancelledSessionRestore.notice(it, "备注", now))
        }
    }

    @Test fun onlyUniqueVerifiedSameConversationCancellationCanBeOffered() {
        val ctx = ConversationCompletion()
        ctx.remember(cancellation(), cancelled, now)
        val found = ctx.resolveRestoration(notice(), "example.chat", "group-A", listOf(cancelled), now)
        assertTrue(found.isVerifiedRestoration)
        assertEquals(42L, found.targetTask?.id)
        assertNull(ctx.resolveRestoration(notice(), "example.chat", "group-B", listOf(cancelled), now).targetTask)
        assertNull(ctx.resolveRestoration(notice(), "example.chat", "", listOf(cancelled), now).targetTask)
        assertNull(ctx.resolveRestoration(notice(), "example.chat", "group-A", listOf(cancelled.copy(version = 3)), now).targetTask)
        assertNull(ctx.resolveRestoration(notice().copy(sourceTimestampMillis = now - 1001), "example.chat", "group-A", listOf(cancelled), now).targetTask)
        val other = cancelled.copy(id = 43, title = "友谊篮球比赛")
        ctx.remember(cancellation(), other, now)
        val ambiguous = ctx.resolveRestoration(notice(), "example.chat", "group-A", listOf(cancelled, other), now)
        assertNull(ambiguous.targetTask)
        assertEquals(listOf(cancelled, other), ambiguous.candidates)
        val parser = LocalTaskParser(nowMillis = { now })
        val selected = parser.selectCandidate(ambiguous, other, emptyList())
        assertTrue(selected.isVerifiedRestoration)
        assertEquals(other.id, CancelledSessionRestore.apply(selected, other, now)?.updatedTask?.id)
        assertNull(parser.selectCandidate(ambiguous, other.copy(id = 44), emptyList()).targetTask)
        assertEquals(cancelled, ctx.resolveRestoration(notice(), "example.chat", "group-A",
            listOf(cancelled, other.copy(deadlineMillis = now)), now).targetTask)
        ctx.remember(cancellation().copy(action = ProposalAction.CREATE), other.copy(isCompleted = false, cancelledAtMillis = null), now)
        assertEquals(cancelled, ctx.resolveRestoration(notice(), "example.chat", "group-A",
            listOf(cancelled, other.copy(isCompleted = false, cancelledAtMillis = null)), now).targetTask)
        ctx.clear()
        assertNull(ctx.resolveRestoration(notice(), "example.chat", "group-A", listOf(cancelled), now).targetTask)
    }

    @Test fun restoreRetainsOriginalAndDoesNotScheduleAlarm() {
        val ctx = ConversationCompletion()
        ctx.remember(cancellation(), cancelled, now)
        val proposal = ctx.resolveRestoration(notice(), "example.chat", "group-A", listOf(cancelled), now)
        val update = requireNotNull(CancelledSessionRestore.apply(proposal, cancelled, now))
        val alarm = requireNotNull(CancelledSessionRestore.apply(proposal, cancelled, now, now + 5000))
        assertTrue(alarm.shouldScheduleNewAlarm)
        assertEquals(now + 5000, alarm.updatedTask.remindAtMillis)
        assertNull(CancelledSessionRestore.apply(proposal, cancelled, now, now))
        assertNull(CancelledSessionRestore.apply(proposal, cancelled, now, now + 60001))
        assertEquals(cancelled.id, update.updatedTask.id)
        assertEquals(cancelled.deadlineMillis, update.updatedTask.deadlineMillis)
        assertEquals(cancelled.placeKeyword, update.updatedTask.placeKeyword)
        assertFalse(update.updatedTask.isCompleted)
        assertNull(update.updatedTask.cancelledAtMillis)
        assertNull(update.updatedTask.remindAtMillis)
        assertFalse(update.shouldScheduleNewAlarm)
        assertNull(CancelledSessionRestore.apply(proposal, update.updatedTask, now))
        assertNull(CancelledSessionRestore.apply(proposal, cancelled.copy(version = 3), now))
        assertNull(CancelledSessionRestore.apply(proposal, cancelled.copy(deadlineMillis = now - 1), now))
    }
}
