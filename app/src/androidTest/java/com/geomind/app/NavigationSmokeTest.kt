package com.geomind.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.onAllNodesWithText
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.PrivacyViewModel
import com.geomind.app.viewmodel.RouteViewModel
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class NavigationSmokeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun showConversationToggle(app: String) {
        // The permission card can fill the viewport before the lazy list composes the whitelist.
        val toggle = hasContentDescription("展开或收起${app}对话框列表")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(toggle)
    }

    @Test fun whitelistUndoSurvivesLeavingPrivacy() {
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").performClick()
        }
        val privacy = ui.runOnIdle { ViewModelProvider(ui.activity)[PrivacyViewModel::class.java] }
        val original = NotificationCaptureStore.config.value
        val entry = FollowedConversation("切页撤销测试", ConversationMatch.EXACT, "a".repeat(64))
        fun conversations() = NotificationCaptureStore.config.value.conversationsForApp("qq")
        try {
            ui.runOnIdle {
                privacy.updateWhitelistConfig { it.withAppConversations("qq", it.conversationsForApp("qq") + entry) }
            }
            ui.onNodeWithText("隐私感知").performClick()
            showConversationToggle("QQ / TIM")
            ui.onNodeWithContentDescription("展开或收起QQ / TIM对话框列表").performScrollTo().performClick()
            ui.onNodeWithContentDescription("移出对话框 切页撤销测试").performScrollTo().performClick()
            ui.runOnIdle { check(entry !in conversations()) }
            ui.onNodeWithText("清单").performClick()
            ui.onNodeWithText("知途 · 事项清单").assertIsDisplayed()
            ui.onNodeWithText("撤销").assertIsDisplayed().performClick()
            ui.runOnIdle { check(entry in conversations()) }
        } finally {
            ui.runOnIdle {
                privacy.updateWhitelistConfig { original }
            }
        }
    }

    @Test fun navigationAndActivityRecreationKeepTheSameSession() {
        ui.onNodeWithText("知途 · 事项清单").assertIsDisplayed()
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").performClick()
        }
        ui.onNodeWithText("顺路路线").performClick()
        ui.onNodeWithText("知途 · 顺路路线规划").assertIsDisplayed()
        val session = ui.runOnIdle { ViewModelProvider(ui.activity)[AppViewModel::class.java].session }
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNodeWithText("知途 · 顺路路线规划").assertIsDisplayed()
        ui.runOnIdle {
            val provider = ViewModelProvider(ui.activity)
            assertSame(session, provider[AppViewModel::class.java].session)
            val previous = session._selectedTaskIds.value
            session._selectedTaskIds.value = setOf(-1L)
            check(-1L in provider[RouteViewModel::class.java].selectedTaskIds.value)
            session._selectedTaskIds.value = previous
        }
        ui.onNodeWithText("隐私感知").performClick()
        ui.onNodeWithText("知途 · 隐私与感知中心").assertIsDisplayed()
        // 筛选不授予读取权限，未连接监听时也可以使用。
        for (app in listOf("QQ / TIM", "微信")) {
            showConversationToggle(app)
            val toggle = ui.onNodeWithContentDescription("展开或收起" + app + "对话框列表")
            toggle.performScrollTo().performClick()
            ui.onNodeWithText("按关键词筛选候选会话").performScrollTo().performTextInput("班级")
            ui.onNodeWithText("班级").performScrollTo().assertIsDisplayed()
            toggle.performScrollTo().performClick()
        }
        ui.onNodeWithText("清单").performClick()
        ui.onNodeWithContentDescription("新建或解析通知").performClick()
        ui.onNodeWithText("手动建清单").assertIsDisplayed()
    }
}
