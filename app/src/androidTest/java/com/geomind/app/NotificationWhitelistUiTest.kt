package com.geomind.app

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.NotificationAppSelectionPreferences
import com.geomind.app.ui.NotificationWhitelistCard
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NotificationWhitelistUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun load(prefs: SharedPreferences): NotificationWhitelistConfig {
        val selection = NotificationAppSelectionPreferences.read(prefs, emptyList())
        return NotificationWhitelistConfig(
            enabledAppIds = selection.enabledAppIds,
            pausedGroupSelections = selection.pausedGroupSelections
        )
    }

    @Test fun appWhitelistDoesNotEnableClearedGroupAfterReload() {
        val prefs = ui.activity.getSharedPreferences("test_empty_whitelist", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val config = mutableStateOf(load(prefs))
        ui.runOnIdle {
            ui.activity.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    NotificationWhitelistCard(config.value, onRemoved = { _, _ -> }) { transform ->
                        val next = transform(config.value)
                        val editor = prefs.edit()
                        NotificationAppSelectionPreferences.write(editor, next)
                        check(editor.commit())
                        config.value = next
                    }
                }
            }
        }

        val group = AppGroup.CAMPUS_STUDY.label
        ui.onNodeWithContentDescription("展开$group").performScrollTo().performClick()
        ui.onNodeWithContentDescription("启停学习通感知").performScrollTo().performClick()
        ui.onNodeWithContentDescription("启停雨课堂感知").performScrollTo().performClick()
        ui.runOnIdle { config.value = load(prefs) }
        ui.onNodeWithContentDescription("批量启停$group").performScrollTo().assertIsOff().performClick()
        ui.onNodeWithContentDescription("批量启停$group").assertIsOff()
        ui.runOnIdle {
            val reopened = load(prefs)
            assertFalse(reopened.isPackageAllowed("com.chaoxing.mobile"))
            assertFalse(reopened.isPackageAllowed("com.xuetangx.ykt"))
            assertTrue(reopened.isPackageAllowed("com.cainiao.wireless"))
            assertEquals(emptySet<String>(), reopened.pausedGroupSelections[AppGroup.CAMPUS_STUDY])
        }
    }
}
