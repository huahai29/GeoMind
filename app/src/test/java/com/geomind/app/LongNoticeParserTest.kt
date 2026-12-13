package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.CampusNotice
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class LongNoticeParserTest {
    private val parser = LocalTaskParser()
    private val sentAt = at(13, 10)

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun parse(text: String, timestamp: Long? = sentAt, tasks: List<TaskEntity> = emptyList(),
                      places: List<PlaceEntity> = emptyList()): List<ParsedProposalItem> =
        parser.parse(text, "测试通知", timestamp, tasks, places)

    @Test fun separatesIndependentEventsWithoutMixingTheirFields() {
        for (separator in listOf("。", "；", "\n", "，另外")) {
            val text = "【班级通知】请互相转告，活动期间请签到。" +
                "物理实验周一下午三点半在实验楼B301，请携带实验服" + separator +
                "体测补测周二上午9点在南区操场，请带校园卡。"
            val items = parse(text)
            assertEquals(2, items.size)
            assertEquals(listOf(at(14, 15, 30), at(15, 9)), items.map { it.patch.deadlineMillis })
            assertEquals(listOf("实验楼B301", "南区操场"), items.map { it.patch.placeKeyword })
        }
    }

    @Test fun labelledLinesAndRequirementsStayWithTheirEvent() {
        val text = """
            【物理实验】请各组做好预习
            日期：2026年12月14日
            时间：下午三点半
            地点：实验楼B301
            请携带实验服，提前签到。

            体测补测
            日期：2026年12月15日
            开始时间：09:00
            地点：南区操场
        """.trimIndent()
        val items = parse(text, timestamp = null)
        assertEquals(2, items.size)
        assertEquals(listOf(at(14, 15, 30), at(15, 9)), items.map { it.patch.deadlineMillis })
        assertEquals(listOf("实验楼B301", "南区操场"), items.map { it.patch.placeKeyword })
        assertTrue(items.first().patch.detailAppend.orEmpty().contains("实验服"))
        assertTrue(items.first().evidenceQuote.contains("时间：下午三点半"))
        val dateInHeading = parse("2026年12月15日班会安排\n时间：下午3点\n地点：图书馆", timestamp = null).single()
        assertEquals(at(15, 15), dateInHeading.patch.deadlineMillis)
        val pasted = parser.parsePastedText(text, "手动粘贴", null, emptyList(), emptyList())
        assertEquals(items.map { it.patch }, pasted.map { it.patch })
        val qq = text.lineSequence().joinToString("\n") { CampusNotice.cleanEnvelope(it, qq = true) }
        assertEquals(items.map { it.patch }, parse(qq, timestamp = null).map { it.patch })
    }

    @Test fun rangesKeepTheStartAndTheOriginalHoursButDoNotGuessEndDates() {
        val sameDay = parse("物理实验2026年12月14日14:00—16:00在实验楼B301进行，请至少提前十分钟签到。").single()
        assertEquals(at(14, 14), sameDay.patch.deadlineMillis)
        assertEquals("实验楼B301", sameDay.patch.placeKeyword)
        assertTrue(sameDay.patch.detailAppend.orEmpty().contains("14:00—16:00"))
        val chinese = parse("班会2026年12月14日下午两点至四点在体育馆举行").single()
        assertEquals(at(14, 14), chinese.patch.deadlineMillis)
        assertTrue(chinese.patch.detailAppend.orEmpty().contains("下午两点至四点"))
        val ambiguous = parse("班会2026年12月14日23:00—01:00在图书馆召开").single()
        assertNull(ambiguous.patch.deadlineMillis)
        assertTrue(ambiguous.timeUncertain)
    }

    @Test fun verifiesWeekdayWhenAnAbsoluteDateIncludesBoth() {
        val item = parse("班会2026年12月14日（周一）下午3点半在图书馆召开", timestamp = null).single()
        assertEquals(at(14, 15, 30), item.patch.deadlineMillis)
        val conflict = parse("班会2026年12月14日（周二）下午3点半在图书馆召开", timestamp = null).single()
        assertNull(conflict.patch.deadlineMillis)
        assertTrue(conflict.timeUncertain)
    }

    @Test fun prefersTheVenueLinkedToTheEventAndFlagsRealConflicts() {
        val route = parse("物理实验周一下午3点半在实验楼B301举行；另外地点：图书馆，体测周二上午9点在南区操场，请带校园卡。")
        assertEquals(listOf("实验楼B301", "南区操场"), route.map { it.patch.placeKeyword })
        val alternatives = parse("班会明天下午3点在图书馆或体育馆召开，请等老师确认。").single()
        assertNull(alternatives.patch.placeKeyword)
        assertTrue(alternatives.changeSummary.orEmpty().contains("地点不明确"))
        val choose = parse("班会明天15:30在图书馆召开\n地点：体育馆").single()
        assertNull(choose.patch.placeKeyword)
        val both = parse("班会明天15:30\n地点：图书馆和体育馆").single()
        assertNull(both.patch.placeKeyword)
        val negative = parse("班会明天15:30，请勿前往图书馆。").single()
        assertNull(negative.patch.placeKeyword)
    }

    @Test fun recognizesAnUnregisteredVenueOnlyWithEvidenceAndRetainsRelativeTimeGuard() {
        val item = parse("【活动安排】请同学们在2026年12月14日下午3点到创新创业中心A502参加社团迎新，统一签到后入场。",
            timestamp = null).single()
        assertEquals("创新创业中心A502", item.patch.placeKeyword)
        assertEquals(at(14, 15), item.patch.deadlineMillis)
        val noDate = parse("班会明天下午三点半在图书馆举行，请准备汇报。", timestamp = null).single()
        assertEquals("图书馆", noDate.patch.placeKeyword)
        assertNull(noDate.patch.deadlineMillis)
        assertTrue(noDate.timeUncertain)
        val alias = PlaceEntity(1, "东区图书馆", "老图", 30.0, 120.0)
        assertEquals("东区图书馆", parse("班会明天15:30在老图召开", places = listOf(alias)).single().patch.placeKeyword)
    }

    @Test fun changesUseNewInformationAndOldMessagesStayBlocked() {
        val old = TaskEntity(id = 3, title = "物理实验", placeKeyword = "三教204",
            deadlineMillis = at(14, 14), sourceTimestampMillis = sentAt)
        val text = "物理实验原定在三教204，改到实验楼B301。\n新时间：2026年12月14日15:00"
        val updated = parse(text, tasks = listOf(old)).single()
        assertEquals(ProposalAction.UPDATE, updated.action)
        assertEquals("实验楼B301", updated.patch.placeKeyword)
        assertEquals(at(14, 15), updated.patch.deadlineMillis)
        assertEquals(ProposalAction.STALE_SOURCE, parse(text, sentAt - 1, listOf(old)).single().action)
    }
}
