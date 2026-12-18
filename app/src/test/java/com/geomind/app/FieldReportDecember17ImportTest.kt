package com.geomind.app

import com.geomind.app.data.entity.SourceType
import com.geomind.app.engine.CampusNotice
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.MessageTime
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.distinctProposals
import com.geomind.app.engine.importCompletion
import com.geomind.app.engine.withReviewedDeadline
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class FieldReportDecember17ImportTest {
    private val previousZone = TimeZone.getDefault()
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val sentAt = at(17, 10)
    private val fixture = JSONArray(javaClass.getResourceAsStream("/field-reports/20261217-imports.json")!!.bufferedReader().use { it.readText() })
    private val parser = LocalTaskParser(nowMillis = { at(17, 10, 5) })

    @Before fun setZone() = TimeZone.setDefault(TimeZone.getTimeZone(zone))
    @After fun restoreZone() = TimeZone.setDefault(previousZone)

    private fun samples(id: String): List<String> {
        val entry = (0 until fixture.length()).map(fixture::getJSONObject).single { it.getString("id") == id }
        return listOfNotNull(entry.getJSONArray("inputs"), entry.optJSONArray("variants")).flatMap { rows ->
            (0 until rows.length()).map(rows::getString)
        }
    }

    // Same segment, fragment-completion and reducer calls as ParseImportUseCase and ImportViewModel;
    // the JVM test does not instantiate Android UI or verify Room persistence.
    private fun import(
        input: String, sent: Long? = sentAt, reference: Long? = sent,
        local: LocalTaskParser = parser
    ): List<ParsedProposalItem> = runBlocking {
        val router = HybridTaskParseRouter(local)
        local.pastedSegments(input, sent, reference).flatMap { segment ->
            val completed = importCompletion(segment.text, "粘贴导入", segment.sent, segment.reference, emptyList())
            if (completed != null) listOf(completed) else router.parse(
                segment.text, "粘贴导入", segment.sent, emptyList(), emptyList(),
                referenceTimestampMillis = segment.reference, allowCloud = { false }
            ).proposals
        }.map { it.copy(sourceType = SourceType.SHARE_TEXT) }.distinctProposals()
    }

    @Test fun classNameAndArrivalRequirementSurviveEnvelopeAndKnownOrMissingSentDate() {
        for (message in samples("02")) {
            val item = import(message).single()
            assertEquals(ProposalAction.CREATE, item.action)
            assertEquals("软件工程课", item.patch.title)
            assertEquals("第二教学楼B203", item.patch.placeKeyword)
            assertEquals(at(18, 8, 30), item.patch.deadlineMillis)
            assertTrue(item.patch.detailAppend.orEmpty(), listOf("08:20", "教材", "笔记本电脑").all { it in item.patch.detailAppend.orEmpty() })
            assertTrue(message.startsWith(item.evidenceQuote))
            assertNull(item.patch.reminderOffsetMillis)
            val unknown = import(message, null).single()
            assertNull(unknown.sourceTimestampMillis)
            assertNull(unknown.patch.deadlineMillis)
            assertTrue(unknown.canChooseDeadline)
            assertTrue(unknown.changeSummary.orEmpty(), "08:30" in unknown.changeSummary.orEmpty())
            assertFalse("新的" in unknown.changeSummary.orEmpty())
            val reviewed = unknown.withReviewedDeadline(at(18, 8, 30))
            assertEquals(ProposalAction.CREATE, reviewed.action)
            assertFalse(reviewed.timeUncertain)
            assertNull(reviewed.sourceTimestampMillis)
        }
    }

    @Test fun referenceDayControlsRelativeDateAcrossMidnightWithoutManufacturingOrigin() {
        val message = samples("02").first()
        val importedLate = import(message, sentAt, local = LocalTaskParser(nowMillis = { at(18, 0, 5) })).single()
        assertEquals(at(18, 8, 30), importedLate.patch.deadlineMillis)
        assertFalse(importedLate.timeUncertain)
        val selectedDay = import(message, null, reference = at(18, 0)).single()
        assertEquals(at(19, 8, 30), selectedDay.patch.deadlineMillis)
        assertNull(selectedDay.sourceTimestampMillis)
        assertEquals(at(18, 0), selectedDay.referenceTimestampMillis)
        assertEquals(at(18, 23, 59), MessageTime.parse("本周五晚上23:59", at(20, 9)))
        assertEquals(at(21, 10), MessageTime.parse("下周一上午十点", sentAt))
        assertNull(MessageTime.parse("本月32日18:00", sentAt))
        assertNull(MessageTime.parse("明天", sentAt))
        assertEquals(at(18, 0), MessageTime.parse("明天凌晨十二点", sentAt))
    }

    @Test fun onlineAssignmentKeepsPlatformNamingAndPolicyWithoutPhysicalPlace() {
        val item = import(samples("03").single()).single()
        assertEquals("提交数据库实验报告", item.patch.title)
        assertEquals(at(18, 23, 59), item.patch.deadlineMillis)
        assertNull(item.patch.placeKeyword)
        val detail = item.patch.detailAppend.orEmpty()
        assertTrue(detail, listOf("提交平台：学习通", "学号+姓名", "逾期不再接收").all { it in detail })
        assertFalse("必带" in detail || "地点不明确" in detail)
    }

    @Test fun bodyTestClockVariantsAllKeepPlaceAndSupplies() {
        for (message in samples("05")) {
            val item = import(message).single()
            assertEquals("体质健康测试", item.patch.title)
            assertEquals("学校南区田径场", item.patch.placeKeyword)
            assertEquals(at(18, 14, 30), item.patch.deadlineMillis)
            assertTrue(item.patch.detailAppend.orEmpty(), listOf("身份证", "校园卡", "运动鞋").all { it in item.patch.detailAppend.orEmpty() })
        }
    }

    @Test fun utilityHeaderDoesNotOverridePayment() {
        val bill = import("【账单提醒】宿舍电费应缴36.80元，请于明天下午六点前完成缴费").single()
        assertEquals("缴纳宿舍电费", bill.patch.title)
        assertEquals(at(18, 18), bill.patch.deadlineMillis)
        assertTrue(bill.patch.detailAppend.orEmpty().contains("36.80元"))
        assertTrue(import("【账单提醒】宿舍电费已缴费").isEmpty())
        assertTrue(import("【账单提醒】会员自动续费").single().patch.title.orEmpty().contains("自动续费"))
    }

    @Test fun utilityBillHasItsOwnLabelAndRelativeMonthNotRenewal() {
        val item = import(samples("08").single()).single()
        assertEquals("缴纳宿舍电费", item.patch.title)
        assertEquals(at(25, 18), item.patch.deadlineMillis)
        assertTrue(item.patch.detailAppend.orEmpty(), listOf("36.80元", "影响正常用电").all { it in item.patch.detailAppend.orEmpty() })
        assertTrue(import("宿舍电费余额不足5元").isEmpty())
        assertTrue(import("宿舍电费已缴费成功，无需缴费").isEmpty())
        assertEquals("会员自动续费防反薅预警", import("会员自动续费明天12:00扣费15元").single().patch.title)
    }

    @Test fun allSeparatorsKeepThreeItemsWithTheirOwnFieldAndEvidence() {
        for (message in samples("09")) {
            val items = import(message)
            assertEquals(items.toString(), listOf("项目讨论会", "体测", "提交计算机网络实验报告"), items.map { it.patch.title })
            assertEquals(listOf("图书馆三楼", "体育馆", null), items.map { it.patch.placeKeyword })
            assertEquals(listOf(at(18, 9), at(18, 15), at(18, 22)), items.map { it.patch.deadlineMillis })
            assertTrue(items.all { it.sourceTimestampMillis == sentAt && it.evidenceQuote in message })
            assertFalse("学习通" in items[0].patch.detailAppend.orEmpty() || "学习通" in items[1].patch.detailAppend.orEmpty())
            assertTrue("学习通" in items[2].patch.detailAppend.orEmpty())
            assertFalse("明天" in items[1].evidenceQuote || "明天" in items[2].evidenceQuote)
            val unknown = import(message, null)
            assertTrue(unknown.all { it.patch.deadlineMillis == null && it.canChooseDeadline })
            assertEquals(3, unknown.size)
            assertEquals(at(18, 21), unknown.last().withReviewedDeadline(at(18, 21)).patch.deadlineMillis)
            assertTrue(unknown.dropLast(1).all { it.patch.deadlineMillis == null })
        }
    }

    @Test fun blankParagraphStopsDateInheritanceAndRangeDoesNotSplit() {
        val message = "明天上午九点在图书馆开班会\n\n下午三点去体育馆参加体测"
        val items = import(message)
        assertEquals(items.toString(), listOf(at(18, 9), at(17, 15)), items.map { it.patch.deadlineMillis })
        assertEquals(1, CampusNotice.scopedClauses("明天上午9:00–10:30在图书馆开班会，请带身份证、校园卡").size)
        assertEquals(1, CampusNotice.scopedClauses("原定明天上午9点在图书馆开班会改到后天下午3点在体育馆开班会").size)
    }

    @Test fun spacedImportAndUnpunctuatedScheduleKeepLocationAndTimeTogether() {
        val spaced = import(samples("10").single())
        assertEquals(spaced.toString(), listOf(at(18, 14), null, at(18, 21)), spaced.map { it.patch.deadlineMillis })
        assertEquals("高等数学补课", spaced[0].patch.title)
        assertEquals("教学楼A301", spaced[0].patch.placeKeyword)
        assertEquals("提交英语作文", spaced[2].patch.title)
        assertFalse("学习通" in spaced[2].patch.detailAppend.orEmpty())

        val runOn = samples("12").single()
        val segments = CampusNotice.scopedClauses(runOn)
        assertEquals(3, segments.size)
        assertEquals(runOn, segments.joinToString("") { it.evidence })
        val items = import(runOn)
        assertEquals(listOf("还书", "体测", "班会"), items.map { it.patch.title })
        assertEquals(listOf(at(18, 9), at(18, 15), at(18, 20)), items.map { it.patch.deadlineMillis })
        assertEquals(listOf("图书馆", "体育馆", "教学楼A301"), items.map { it.patch.placeKeyword })
    }

    @Test fun eightParagraphsKeepExamRechargeAndPreparationSeparate() {
        val input = samples("13").single()
        val items = import(input)
        assertEquals(items.toString(), 8, items.size)
        assertEquals(listOf(at(18, 8, 30), null, at(18, 14, 30), at(17, 23, 59), at(19, 16), at(18, 12), null, at(21, 10)),
            items.map { it.patch.deadlineMillis })
        assertEquals("大学英语考试", items[0].patch.title)
        assertEquals("教学楼A301", items[0].patch.placeKeyword)
        assertTrue(items[0].patch.detailAppend.orEmpty(), listOf("08:15", "身份证", "学生证").all { it in items[0].patch.detailAppend.orEmpty() })
        assertEquals("学武楼B203", items[2].patch.placeKeyword)
        assertTrue(items[2].patch.detailAppend.orEmpty(), "学校南门打印店打印两份纸质版项目报告" in items[2].patch.detailAppend.orEmpty())
        assertTrue(items[4].patch.detailAppend.orEmpty(), "穿运动鞋" in items[4].patch.detailAppend.orEmpty())
        assertEquals("宿舍电费充值", items[5].patch.title)
        assertTrue(items[5].patch.detailAppend.orEmpty(), listOf("不足五元", "50元").all { it in items[5].patch.detailAppend.orEmpty() })
        assertEquals("归还《计算机网络》", items[7].patch.title)
        for (index in listOf(0, 5)) assertEquals(items[index].patch, import(input.split("\n\n")[index]).single().patch)
    }
    @Test fun statementsAndQuestionCannotCreateANewAgendaItem() {
        for (text in listOf(
            "明天下午两点不用去体育馆参加体测",
            "其他班明天下午两点去体育馆参加体测",
            "如果下雨，明天下午两点在体育馆参加体测",
            "下午两点在体育馆参加体测吗？",
            "明天下午两点在体育馆参加体测？",
            "体测成绩已发布"
        )) assertTrue(text, import(text).isEmpty())
        val active = import("上午九点在图书馆开班会已经结束，下午三点去体育馆参加体测").single()
        assertEquals("体测", active.patch.title)
        assertEquals("体育馆", active.patch.placeKeyword)
        val ambiguous = import("明天两点在体育馆参加体测").single()
        assertNull(ambiguous.patch.deadlineMillis)
        assertTrue(ambiguous.canChooseDeadline)
        assertTrue("上午或下午" in ambiguous.changeSummary.orEmpty())
    }

    @Test fun printedAssignmentCanStillHaveAPhysicalPlace() {
        val item = import("纸质实验报告请于明天下午三点前交到教务处。").single()
        assertEquals("提交纸质实验报告", item.patch.title)
        assertEquals("教务处", item.patch.placeKeyword)
        assertEquals(at(18, 15), item.patch.deadlineMillis)
    }

}
