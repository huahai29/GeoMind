package com.geomind.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.viewmodel.AppViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ProposalReviewUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun confirmInferredTimeThenShowNextItemFromSameScreenshot() {
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").performClick()
        }
        val session = ui.runOnIdle { ViewModelProvider(ui.activity)[AppViewModel::class.java].session }
        val tasks = TaskRepository(GeoMindDatabase.getInstance(session.application))
        val whenDue = System.currentTimeMillis() + 86400000L
        val first = ParsedProposalItem(
            action = ProposalAction.NEEDS_REVIEW, timeUncertain = true,
            patch = TaskPatch(title = "体测补测", deadlineMillis = whenDue), evidenceQuote = "体测补测",
            sourceApp = "截屏", sourceTimestampMillis = null
        )
        val next = ParsedProposalItem(
            action = ProposalAction.CREATE, patch = TaskPatch(title = "取菜鸟快递"),
            evidenceQuote = "取菜鸟快递", sourceApp = "截屏", sourceTimestampMillis = null
        )
        try {
            ui.runOnIdle { session._pendingProposals.value = listOf(first, next) }
            ui.onNodeWithText("按此时间继续").performClick()
            ui.onNodeWithText("修改时间").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("确认写入清单").performClick()
            ui.waitUntil(10000) { session._pendingProposals.value == listOf(next) }
            ui.onNodeWithText("标题：取菜鸟快递").assertIsDisplayed()
            ui.onNodeWithText("忽略此条").performClick()
            ui.waitUntil(5000) { session._pendingProposals.value.isEmpty() }
            val saved = runBlocking { tasks.activeTasks() }.single { it.deadlineMillis == whenDue }
            assertEquals("体测补测", saved.title)
            assertNull(saved.remindAtMillis)
        } finally {
            runBlocking {
                tasks.activeTasks().find { it.deadlineMillis == whenDue && it.title == "体测补测" }?.let { tasks.delete(it) }
            }
        }
    }

    @Test fun selectTargetKeepRoomAndAcceptOnlyTheNote() {
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").performClick()
        }
        val session = ui.runOnIdle { ViewModelProvider(ui.activity)[AppViewModel::class.java].session }
        val tasks = TaskRepository(GeoMindDatabase.getInstance(session.application))
        val id = runBlocking { tasks.insertWithReminder(TaskEntity(title = "测试答辩", placeKeyword = "A101")) }
        try {
            val task = requireNotNull(runBlocking { tasks.findTask(id) })
            ui.waitUntil(5000) { session.tasks.value.any { it.id == id } }
            val item = ParsedProposalItem(
                action = ProposalAction.NEEDS_REVIEW, pendingAction = ProposalAction.UPDATE,
                candidates = listOf(task), patch = TaskPatch(placeKeyword = "B203", detailAppend = "携带纸质报告"),
                sourceApp = "测试群", sourceTimestampMillis = System.currentTimeMillis(),
                routeLayer = ConversationCompletion.LAYER, evidenceQuote = "地点在 B203，携带纸质报告"
            )
            ui.runOnIdle { session._pendingProposals.value = listOf(item) }
            ui.onNodeWithText("选择对应事项").assertIsDisplayed()
            ui.onNodeWithText("测试答辩 · A101", substring = true).performScrollTo().performClick()
            ui.onNodeWithText("核对冲突信息").assertIsDisplayed()
            ui.onNodeWithText("保留原地点").performScrollTo().performClick()
            assertEquals(task, runBlocking { tasks.findTask(id) })
            ui.onNodeWithText("确认更新").performClick()
            ui.waitUntil(10000) { session._pendingProposals.value.isEmpty() }
            val result = requireNotNull(runBlocking { tasks.findTask(id) })
            assertEquals("A101", result.placeKeyword)
            assertEquals("携带纸质报告", result.detail)
            assertNull(result.remindAtMillis)
            assertEquals(task.version + 1, result.version)

            val fill = item.copy(
                action = ProposalAction.UPDATE, targetTask = result, candidates = emptyList(), pendingAction = null,
                patch = TaskPatch(deadlineMillis = System.currentTimeMillis() + 3600000),
                operationId = java.util.UUID.randomUUID().toString()
            )
            ui.runOnIdle { session._pendingProposals.value = listOf(fill) }
            ui.onNodeWithText("补充已有事项").assertIsDisplayed()
            ui.onNodeWithText("放弃变更").performClick()
            ui.waitUntil(10000) { session._pendingProposals.value.isEmpty() }
            assertEquals(result, runBlocking { tasks.findTask(id) })
        } finally {
            runBlocking { tasks.findTask(id)?.let { tasks.delete(it) } }
        }
    }
}
