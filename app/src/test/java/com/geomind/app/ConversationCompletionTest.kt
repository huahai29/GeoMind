package com.geomind.app

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.PatchField
import com.geomind.app.engine.missingScheduleFields
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import org.junit.Assert.*
import org.junit.Test

class ConversationCompletionTest {
    private val context = ConversationCompletion()
    private val start = 1_900_000_000_000L
    private val window = 30 * 60_000L
    private val task = TaskEntity(
        id = 1, title = "软件工程答辩", category = TaskCategory.LIFE,
        sourceType = SourceType.NOTIFICATION, sourceApp = "QQ",
        sourceTimestampMillis = start, updatedAtMillis = start, deadlineMillis = start + 86_400_000L
    )
    private val original = ParsedProposalItem(
        action = ProposalAction.CREATE,
        patch = TaskPatch(title = task.title, deadlineMillis = task.deadlineMillis),
        evidenceQuote = "明天下午三点进行软件工程答辩", sourceApp = "QQ",
        sourceType = SourceType.NOTIFICATION, sourceTimestampMillis = start,
        notificationPackage = "com.tencent.mobileqq", notificationConversationKey = "a".repeat(64)
    )

    private fun fragment(sentAt: Long? = start + 60_000L) = original.copy(
        operationId = "fragment", action = ProposalAction.NEEDS_REVIEW,
        pendingAction = ProposalAction.UPDATE, routeLayer = ConversationCompletion.LAYER,
        evidenceQuote = "地点在学武楼 B203", patch = TaskPatch(placeKeyword = "学武楼 B203"),
        sourceTimestampMillis = sentAt, referenceTimestampMillis = sentAt
    )

    private fun assertUnlinked(item: ParsedProposalItem) {
        assertEquals(ProposalAction.NEEDS_REVIEW, item.action)
        assertNull(item.targetTask)
        assertTrue(item.candidates.isEmpty())
    }

    @Test fun realCampusMessageAndSupplementRemainTwoIndependentDecisions() {
        val first = LocalTaskParser().parse(
            "明天下午三点进行软件工程课程答辩", "QQ", start, emptyList(), emptyList()
        ).single()
        assertEquals(ProposalAction.CREATE, first.action)
        assertNotNull(first.patch.deadlineMillis)
        assertNull(first.patch.placeKeyword)
        val supplement = requireNotNull(ConversationCompletion.fragment(
            "班长：地点在学武楼 B203，每组记得携带纸质报告。", "QQ", start + 1000
        )).copy(notificationPackage = original.notificationPackage, notificationConversationKey = original.notificationConversationKey)
        val saved = task.copy(title = requireNotNull(first.patch.title), deadlineMillis = first.patch.deadlineMillis)
        assertUnlinked(context.resolve(supplement, listOf(saved), start + 1000))
        context.remember(original, saved, start)
        val suggestion = context.resolve(supplement, listOf(saved), start + 1000)
        assertEquals(ProposalAction.UPDATE, suggestion.action)
        assertEquals("学武楼 B203", suggestion.patch.placeKeyword)
        assertEquals("每组记得携带纸质报告", suggestion.patch.detailAppend)
    }

    @Test fun onlyApplicableFieldsAreMissing() {
        assertEquals(setOf(PatchField.PLACE), task.missingScheduleFields())
        assertEquals(setOf(PatchField.DEADLINE), task.copy(placeId = 5L, deadlineMillis = null).missingScheduleFields())
        assertTrue(task.copy(title = "线上答辩").missingScheduleFields().isEmpty())
        assertTrue(task.copy(title = "作业提交", category = TaskCategory.STUDY).missingScheduleFields().isEmpty())
        assertTrue(task.copy(category = TaskCategory.DELIVERY, deadlineMillis = null).missingScheduleFields().isEmpty())
        assertTrue(task.copy(isCompleted = true, deadlineMillis = null).missingScheduleFields().isEmpty())
    }

    @Test fun oneConfirmedTaskOffersOnlyTheMissingFieldIncludingAtWindowBoundary() {
        context.remember(original, task, start)
        val incoming = fragment(start + window)
        val result = context.resolve(incoming, listOf(task), start + window)
        assertEquals(ProposalAction.UPDATE, result.action)
        assertEquals(task, result.targetTask)
        assertEquals(incoming.patch, result.patch)
        assertEquals(incoming.operationId, result.operationId)
        assertEquals(incoming.notificationConversationKey, result.notificationConversationKey)
        assertUnlinked(context.resolve(fragment(start + window + 1), listOf(task), start + window + 1))
    }

    @Test fun multipleConfirmedTasksRequireAnExplicitChoiceEvenIfOneIsNewer() {
        val other = task.copy(id = 2, title = "年级会议", sourceTimestampMillis = start + 1)
        context.remember(original, task, start)
        context.remember(original.copy(
            operationId = "other", sourceTimestampMillis = start + 1,
            patch = original.patch.copy(title = other.title), evidenceQuote = "明天下午三点开年级会议"
        ), other, start + 1)
        val incoming = fragment()
        val review = context.resolve(incoming, listOf(other, task), start + 60_000L)
        assertEquals(ProposalAction.NEEDS_REVIEW, review.action)
        assertNull(review.targetTask)
        assertEquals(setOf(task, other), review.candidates.toSet())
        val selected = LocalTaskParser().selectCandidate(review, task, emptyList())
        assertEquals(ProposalAction.UPDATE, selected.action)
        assertEquals(task, selected.targetTask)
        assertEquals(incoming.patch, selected.patch)
        assertEquals(incoming.operationId, selected.operationId)
    }

    @Test fun neitherAppNameNorConversationTitleCanSubstituteForIdentity() {
        context.remember(original, task, start)
        for (incoming in listOf(
            fragment().copy(notificationConversationKey = null),
            fragment().copy(notificationConversationKey = "b".repeat(64)),
            fragment().copy(notificationPackage = "com.tencent.mm"),
            fragment().copy(sourceType = SourceType.SHARE_TEXT)
        )) {
            assertUnlinked(context.resolve(incoming, listOf(task), start + 60_000L))
        }
    }

    @Test fun unknownOrOlderSendTimeNeverUsesReceptionTimeToLink() {
        context.remember(original, task, start)
        for (stamp in listOf(null, start - 1)) {
            val incoming = fragment(stamp).copy(referenceTimestampMillis = start + 60_000L)
            assertUnlinked(context.resolve(incoming, listOf(task), start + 60_000L))
        }
    }

    @Test fun clearingRestartAndDelayedReplayLoseTheContext() {
        context.remember(original, task, start)
        val now = start + 60_000L
        assertUnlinked(ConversationCompletion().resolve(fragment(), listOf(task), now))
        context.clear()
        assertUnlinked(context.resolve(fragment(), listOf(task), now))
        context.remember(original, task, start)
        assertUnlinked(context.resolve(fragment(), listOf(task), start + window + 1))
    }

    @Test fun deletedCompletedCancelledOrRevisedTasksCannotBeReused() {
        context.remember(original, task, start)
        val now = start + 60_000L
        for (current in listOf(
            task.copy(isCompleted = true),
            task.copy(cancelledAtMillis = start + 1),
            task.copy(version = 2)
        )) {
            assertUnlinked(context.resolve(fragment(), listOf(current), now))
        }
        assertUnlinked(context.resolve(fragment(), emptyList(), now))
    }

    @Test fun combinedSupplementCannotSilentlyReplaceAnExistingVenue() {
        val located = task.copy(placeKeyword = "A101")
        context.remember(original.copy(patch = original.patch.copy(placeKeyword = "A101")), located, start)
        val incoming = fragment().copy(patch = TaskPatch(placeKeyword = "B203", detailAppend = "带纸质报告"))
        val review = context.resolve(incoming, listOf(located), start + 60_000L)
        assertNotEquals(ProposalAction.UPDATE, review.action)
    }
}
