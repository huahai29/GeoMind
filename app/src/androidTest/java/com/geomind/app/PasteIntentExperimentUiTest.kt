package com.geomind.app

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test

class PasteIntentExperimentUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun samePasteSupportsBothModesAndClosingRestoresOff() {
        // Existing first-start map disclosure can be dismissed without accepting map access.
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").performClick()
        }
        ui.onNodeWithText("粘贴文本").performClick()
        ui.onNodeWithContentDescription("端侧小模型实验").performScrollTo().assertIsOff()
        ui.onNodeWithTag("paste-notice-input").performScrollTo().performTextInput("宿舍快没电了，记得明天充五十块")
        ui.onNodeWithText("本机试跑").performScrollTo().performClick()
        awaitText("A · L1 本机提议：0 条")
        ui.onNodeWithText("B · 额外模型提示：1 条").assertDoesNotExist()
        ui.onNodeWithContentDescription("端侧小模型实验").performScrollTo().performClick()
        ui.onNodeWithText("本机试跑").performScrollTo().performClick()
        awaitText("A · L1 本机提议：0 条")
        awaitText("B · 额外模型提示：1 条")
        ui.onNodeWithText("开始解析").assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("粘贴文本").performClick()
        ui.onNodeWithContentDescription("端侧小模型实验").performScrollTo().assertIsOff()
        ui.onNodeWithText("A · L1 本机提议：0 条").assertDoesNotExist()
    }

    private fun awaitText(text: String) {
        ui.waitUntil(timeoutMillis = 5_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
