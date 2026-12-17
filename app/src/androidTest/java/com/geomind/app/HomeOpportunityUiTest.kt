package com.geomind.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocationSample
import com.geomind.app.engine.PreparationKey
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.homeOpportunity
import com.geomind.app.ui.HomeOpportunityCard
import org.junit.Rule
import org.junit.Test

class HomeOpportunityUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun confirmingPrintingChangesSuggestionAndRevocationHidesIt() {
        val now = 1_800_000_000_000L
        val fix = LocationSample(GeoPoint("起点", 24.6, 118.3), 1000L, 10f)
        val hall = PlaceEntity(id = 1, name = "学武楼", latitude = 24.6, longitude = 118.303)
        val shop = hall.copy(id = 2, name = "服务点", longitude = 118.301)
        val tasks = listOf(
            TaskEntity(id = 1, title = "答辩", placeId = 1, deadlineMillis = now + 17 * 60_000L),
            TaskEntity(id = 2, title = "打印报告", placeId = 2),
            TaskEntity(id = 3, title = "取快递", placeId = 2)
        )
        val selected = mutableStateOf<PreparationKey?>(null)
        val allowed = mutableStateOf(true)
        ui.runOnIdle {
            ui.activity.setContent {
                val card = RouteDetourEngine().homeOpportunity(tasks, listOf(hall, shop), fix,
                    allowed.value, now, 1000L, selected.value)
                if (card != null) HomeOpportunityCard(card, { "14:30" }) { selected.value = it }
            }
        }
        ui.onNodeWithText("顺路可办 · 取快递").assertIsDisplayed()
        ui.onNodeWithText("设为必要准备 · 打印报告").performClick()
        ui.onNodeWithText("先完成必要准备 · 打印报告").assertIsDisplayed()
        ui.onNodeWithText("离线直线估算", substring = true).assertIsDisplayed()
        ui.onNodeWithText("已设为必要准备 · 打印报告").performClick()
        ui.onNodeWithText("顺路可办 · 取快递").assertIsDisplayed()
        ui.runOnIdle { allowed.value = false }
        ui.onNodeWithText("顺路可办 · 取快递").assertDoesNotExist()
    }
}
