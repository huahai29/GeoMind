package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.PrivacyMasker
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.RouteDetourEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 1 核心引擎单元测试（纯本地验证：脱敏、增量 Patch、防旧截图倒覆盖、自选待办顺路排序）
 */
class GeoMindCoreTest {

    @Test
    fun testFullRequestMaskingAndRestore() {
        val masker = PrivacyMasker()
        val oldTask = TaskEntity(
            id = 42L,
            title = "东区菜鸟驿站取快递",
            detail = "取件码：3-2-104，联系13812345678",
            category = TaskCategory.DELIVERY
        )
        val bundle = masker.buildMaskedBundle(
            rawText = "您的包裹取件码3-2-104已滞留，联系13812345678",
            activeTasks = listOf(oldTask)
        )

        // 外发文本与候选事项 detail 均不含真实手机号与取件码
        assertFalse(bundle.maskedText.contains("13812345678"))
        assertFalse(bundle.maskedText.contains("3-2-104"))
        assertFalse(bundle.candidates.first().maskedDetail.contains("3-2-104"))
        assertEquals("T1", bundle.candidates.first().tempId)
        assertEquals(42L, bundle.session.resolveTaskId("T1"))
        assertTrue(bundle.session.restore(bundle.maskedText).contains("3-2-104"))
    }

    @Test
    fun testMultiItemParseWithPatchAndStaleGuard() {
        val parser = LocalTaskParser()
        val now = 1_796_970_000_000L
        val existingClass = TaskEntity(
            id = 1L,
            title = "大物实验课",
            detail = "需携带纸质预习报告",
            category = TaskCategory.CLASS_VENUE,
            placeKeyword = "三教204",
            deadlineMillis = now + 86_400_000L,
            sourceTimestampMillis = now
        )

        // 1. 同一条群消息同时修改旧事项 + 新增新事项，且未提及新时间时保留 null
        val mixedMsg = "明天上午的大物实验改到实验楼B301；另外体测补测明天下午4点在南区操场，必带校园卡"
        val items = parser.parse(mixedMsg, "QQ群", now + 60_000L, listOf(existingClass), emptyList())
        assertEquals(2, items.size)
        assertEquals(ProposalAction.UPDATE, items[0].action)
        assertEquals("实验楼B301", items[0].patch.placeKeyword)
        assertNull(items[0].patch.deadlineMillis)
        assertEquals(ProposalAction.CREATE, items[1].action)

        // 2. 翻出更早时间的旧截图，必须触发 STALE_SOURCE 阻止倒覆盖
        val staleItems = parser.parse(
            rawText = "大物实验课仍在三教204上课",
            sourceApp = "旧截屏",
            messageTimestampMillis = now - 3600_000L,
            activeTasks = listOf(existingClass.copy(placeKeyword = "实验楼B301")),
            knownPlaces = emptyList()
        )
        assertEquals(1, staleItems.size)
        assertEquals(ProposalAction.STALE_SOURCE, staleItems[0].action)
    }

    @Test
    fun testSelectiveMultiStopRouteDetourCalculation() {
        val engine = RouteDetourEngine()
        val pPrint = PlaceEntity(id = 1, name = "打印店", latitude = 34.2459, longitude = 108.9136, closeHour = 21)
        val pExpress = PlaceEntity(id = 2, name = "东区菜鸟驿站", latitude = 34.2466, longitude = 108.9148, closeHour = 21)
        val pDorm = PlaceEntity(id = 3, name = "南区宿舍", latitude = 34.2485, longitude = 108.9162, isCommonDestination = true)

        val t1 = TaskEntity(id = 10, title = "打印报告", placeId = 1, placeKeyword = "打印店")
        val t2 = TaskEntity(id = 11, title = "取快递", placeId = 2, placeKeyword = "东区菜鸟驿站")

        val result = engine.planRoute(
            start = GeoPoint("三教", 34.2452, 108.9125),
            selectedTasks = listOf(t2, t1), // 故意乱序传入
            placeMap = mapOf(1L to pPrint, 2L to pExpress, 3L to pDorm),
            destination = pDorm
        )

        assertEquals(2, result.stops.size)
        assertEquals("打印店", result.stops[0].place.name) // 先顺路去更近的打印店
        assertEquals("东区菜鸟驿站", result.stops[1].place.name)
        assertTrue((result.detourMinutes ?: -1) >= 0)
    }
}
