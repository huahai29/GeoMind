package com.geomind.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsSelected
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.onAllNodesWithText
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.RouteViewModel
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class NavigationSmokeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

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
        // 未授予通知使用权的模拟器上也应能进入手动配置，不写入真实白名单。
        for (app in listOf("QQ / TIM", "微信")) {
            val toggle = ui.onNodeWithContentDescription("展开或收起" + app + "对话框列表")
            toggle.performScrollTo().performClick()
            ui.onNodeWithText("关键词").performScrollTo().performClick().assertIsSelected()
            ui.onNodeWithText("例如：班级").performScrollTo().assertIsDisplayed()
            toggle.performScrollTo().performClick()
        }
        ui.onNodeWithText("清单").performClick()
        ui.onNodeWithContentDescription("新建或解析通知").performClick()
        ui.onNodeWithText("手动建清单").assertIsDisplayed()
    }
}
