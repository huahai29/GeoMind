package com.geomind.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import com.geomind.app.engine.LocalIntentPasteExperiment
import com.geomind.app.viewmodel.PasteIntentExperimentViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PasteIntentExperimentUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun samePasteSupportsBothModesAndClosingRestoresOff() {
        if (ui.onAllNodesWithText("仅通知使用").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("仅通知使用").activate()
        }
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[PasteIntentExperimentViewModel::class.java] }
        val toggle = ui.onNodeWithContentDescription("端侧小模型实验")
        val input = "宿舍快没电了，记得明天充五十块"
        ui.onNodeWithText("粘贴文本").activate()
        toggle.performScrollTo().assertIsOff()
        ui.onNodeWithTag("paste-notice-input").performScrollTo().performTextReplacement(input)

        val off = runPreview(vm, false)
        assertEquals(LocalIntentPasteExperiment.Status.OFF, off.modelStatus)
        ui.onNodeWithTag("paste-trial-model").assertDoesNotExist()

        toggle.performScrollTo().activate()
        toggle.assertIsOn()
        ui.onNodeWithTag("paste-trial-local").assertDoesNotExist()
        ui.onNodeWithTag("paste-notice-input").assertTextContains(input)
        val on = runPreview(vm, true)
        assertEquals(off.localCount, on.localCount)
        assertEquals(LocalIntentPasteExperiment.Status.SCORED, on.modelStatus)
        ui.onNodeWithTag("paste-trial-model").performScrollTo().assertIsDisplayed()
            .assertTextContains("${on.hintCount} 条", substring = true)

        ui.onNodeWithText("开始解析").assertIsEnabled()
        ui.onNodeWithText("取消").activate()
        ui.onNodeWithText("粘贴文本").activate()
        toggle.performScrollTo().assertIsOff()
        ui.onNodeWithTag("paste-trial-local").assertDoesNotExist()
        ui.onNodeWithTag("paste-trial-model").assertDoesNotExist()
    }

    // Avoid injecting taps while the dialog or keyboard is moving the scroll viewport.
    private fun SemanticsNodeInteraction.activate() {
        assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun runPreview(vm: PasteIntentExperimentViewModel, enabled: Boolean): LocalIntentPasteExperiment.Preview {
        val phase = if (enabled) "L1 + model" else "L1 only"
        ui.onNodeWithTag("paste-trial-run").performScrollTo().activate()
        ui.waitUntil(conditionDescription = "$phase preview to complete", timeoutMillis = 5_000) {
            val state = vm.state.value
            state.failed || state.result != null
        }
        val state = vm.state.value
        assertEquals(phase, enabled, state.enabled)
        val result = checkNotNull(state.result) { "$phase preview failed" }
        ui.onNodeWithTag("paste-trial-local").performScrollTo().assertIsDisplayed()
            .assertTextContains("${result.localCount} 条", substring = true)
        return result
    }
}
