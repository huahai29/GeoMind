package com.geomind.app

import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.withReviewedDeadline
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RequestedCampusActionTest {
    private val parser = LocalTaskParser()
    private val sentAt = at(13, 10)
    private val notice = "下午1：00老师要来宿舍检查卫生，请于中午12：00到达图书馆领取扫把"

    private fun at(day: Int, hour: Int) =
        LocalDateTime.of(2026, 12, day, hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun parse(text: String, timestamp: Long? = sentAt) =
        parser.parse(text, "测试通知", timestamp, emptyList(), emptyList()).single()

    @Test fun actionUsesItsOwnTimePlaceAndTitle() {
        val item = parse(notice)
        assertEquals(ProposalAction.CREATE, item.action)
        assertEquals("领取扫把", item.patch.title)
        assertEquals(at(13, 12), item.patch.deadlineMillis)
        assertEquals("图书馆", item.patch.placeKeyword)
        assertEquals(notice, item.evidenceQuote)
    }

    @Test fun pasteWithoutDateCanStillBeConfirmedManually() {
        val item = parser.parsePastedText(notice, "手动粘贴", null, emptyList(), emptyList()).single()
        assertEquals(ProposalAction.NEEDS_REVIEW, item.action)
        assertNull(item.patch.deadlineMillis)
        assertEquals("领取扫把", item.patch.title)
        assertEquals("图书馆", item.patch.placeKeyword)
        assertTrue(item.canChooseDeadline)
        assertEquals("图书馆", item.withReviewedDeadline(at(13, 12)).patch.placeKeyword)
    }

    @Test fun neverBorrowsABackgroundVenueOrDate() {
        val noPlace = parse("下午1点到宿舍检查卫生，请于中午12点领取扫把")
        assertEquals(at(13, 12), noPlace.patch.deadlineMillis)
        assertNull(noPlace.patch.placeKeyword)
        val noDate = parse("明天下午1点老师来宿舍检查卫生，请于中午12点到图书馆领取扫把")
        assertNull(noDate.patch.deadlineMillis)
        assertTrue(noDate.canChooseDeadline)
        val explicitDate = parse("明天下午1点老师来宿舍检查卫生，请于2026年12月14日中午12点到图书馆领取扫把", null)
        assertEquals(at(14, 12), explicitDate.patch.deadlineMillis)
    }

    @Test fun conflictingActionsOrVenuesDoNotProduceAnArbitraryAppointment() {
        val twoCalls = parse("请于12:00到图书馆领取扫把，请于13:00到体育馆归还扫把")
        assertEquals(ProposalAction.NEEDS_REVIEW, twoCalls.action)
        assertNull(twoCalls.patch.deadlineMillis)
        assertNull(twoCalls.patch.placeKeyword)
        val twoTimes = parse("请于12:00或13:00到图书馆领取扫把")
        assertNull(twoTimes.patch.deadlineMillis)
        val twoPlaces = parse("请于中午12点到图书馆或体育馆领取扫把")
        assertEquals(at(13, 12), twoPlaces.patch.deadlineMillis)
        assertNull(twoPlaces.patch.placeKeyword)
    }
}
