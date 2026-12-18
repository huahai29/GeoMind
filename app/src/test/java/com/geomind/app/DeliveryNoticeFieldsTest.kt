package com.geomind.app

import com.geomind.app.engine.HybridTaskParseRouter
import kotlinx.coroutines.runBlocking
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ProposalAction
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DeliveryNoticeFieldsTest {
    private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val sent = at(17, 10)
    private fun parse(text: String, time: Long? = sent) = LocalTaskParser().parsePastedText(
        text, "手动粘贴", time, emptyList(), emptyList()
    ).single()
    private fun notice(code: String) =
        "【菜鸟驿站】您的中通包裹已到达学校东门菜鸟驿站，请凭取件码${code}及时领取，今日营业至晚上9点。"

    @Test fun noSyntheticDeadlineFromPickupCodesOrOpeningHours() {
        for (code in listOf("3-2-584", "4-6-584", "835621")) {
            val item = parse(notice(code))
            assertEquals(ProposalAction.CREATE, item.action)
            assertNull(code, item.patch.deadlineMillis)
            assertEquals("学校东门菜鸟驿站", item.patch.placeKeyword)
            val detail = item.patch.detailAppend.orEmpty()
            assertTrue(detail, "中通" in detail && code in detail && "今日营业至21:00" in detail)
        }
    }

    @Test fun unknownSourceWithNoPromisedDeadlineDoesNotAskForATime() {
        val item = parse(notice("3-2-584"), null)
        assertNull(item.sourceTimestampMillis)
        assertNull(item.patch.deadlineMillis)
        assertFalse(item.timeUncertain)
    }

    @Test fun explicitPickupCutoffIndependentFromBusinessHoursAndCode() {
        for (code in listOf("3-2-584", "4-6-584", "835621")) {
            val text = "包裹已到学校西门菜鸟驿站，取件码${code}，今日营业至晚上9点，请于明晚8点前取件。"
            assertEquals(at(18, 20), parse(text).patch.deadlineMillis)
            assertEquals("学校西门菜鸟驿站", parse(text).patch.placeKeyword)
            assertNull(parse(text, null).patch.deadlineMillis)
            assertTrue(parse(text, null).timeUncertain)
        }
    }

    @Test fun standardNoticeRemainsLocalWithoutDisclosingItsCode() = runBlocking {
        val proposal = HybridTaskParseRouter().parse(notice("3-2-584"), "短信", sent, emptyList(), emptyList())
        assertEquals(HybridTaskParseRouter.ROUTE_LAYER_L1, proposal.routeLayer)
        assertFalse(proposal.proposals.single().maskedPreview.orEmpty().contains("3-2-584"))
        assertNull(proposal.proposals.single().patch.deadlineMillis)
    }

    @Test fun unsupportedNegatedAndConflictingDeadlinesCannotInventATime() {
        for (clause in listOf("无需在明晚9点前取件", "下月1日下午6点之前取件",
            "请于明晚8点前取件，请于明晚9点前取件")) {
            assertNull(clause, parse("顺丰快递已到北门丰巢柜，取件码835621，$clause。").patch.deadlineMillis)
        }
    }

    @Test fun sameNoticeWithAnExplicitDateCanResolveWithoutAMessageTimestamp() {
        val item = parse("顺丰快递已到北门丰巢柜，取件码835621，取件截止时间为2026年12月18日20:00。", null)
        assertEquals(at(18, 20), item.patch.deadlineMillis)
        assertNull(item.sourceTimestampMillis)
    }

    @Test fun arrivalAndOpeningTimesAreNotPickupCutoffs() {
        val item = parse("【丰巢】您的顺丰快递今天上午8点已存入学生公寓五号楼丰巢快递柜，取件码835621。")
        assertEquals("学生公寓五号楼丰巢快递柜", item.patch.placeKeyword)
        assertNull(item.patch.deadlineMillis)
        assertTrue(item.patch.detailAppend.orEmpty().contains("顺丰"))
    }
}
