package com.geomind.app

import com.geomind.app.engine.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CampusFieldsTest {
    private val base = LocalDate.of(2026, 12, 18).atStartOfDay(ZoneId.systemDefault())
    private fun at(hour: Long) = base.plusHours(hour).toInstant().toEpochMilli()
    private val model by lazy {
        val path = "src/debug/assets/" + PortableIntentClassifier.ASSET_PATH
        PortableIntentClassifier.fromJson(listOf(File(path), File("app", path)).first { it.isFile }.readText())
    }
    private fun parse(text: String) = runBlocking {
        HybridTaskParseRouter().parseTraced(text, "粘贴", null, emptyList(), emptyList(),
            referenceTimestampMillis = at(0), probe = null, assist = model,
            allowCloud = { false }).proposals.map { it.patch }
    }

    @Test fun pairFieldsByActionEvenIfRulesAndModelReturnOutOfOrder() {
        val items = parse("明天上午九点在教学楼B203领取教材，下午三点在实验楼A305归还器材")
        assertEquals(listOf("领取教材","归还器材"), items.map { it.title })
        assertEquals(listOf("教学楼B203","实验楼A305"), items.map { it.placeKeyword })
        assertEquals(listOf(at(33),at(39)), items.map { it.deadlineMillis })
    }

    @Test fun consecutiveEveningHoursStayOnSameDate() {
        val items = parse("明天晚上八点在实验楼A301开组会，九点去图书馆还书")
        assertEquals(listOf("组会","还书"), items.map { it.title })
        assertEquals(listOf(at(44),at(45)), items.map { it.deadlineMillis })
        assertEquals(listOf("实验楼A301","图书馆"), items.map { it.placeKeyword })
    }

    @Test fun stripClockFromActionWithoutDroppingObject() {
        assertEquals("取回证书", CampusActionTitle.concise("九点取回证书", null))
        assertNull(CampusActionTitle.concise("已经取回证书", null))
    }

    @Test fun noPeriodAcrossAmbiguousBoundary() {
        assertEquals("明天", MessageTime.continuationDate("明天", "明天上午十点开会", "两点还书"))
        assertEquals("明天", MessageTime.continuationDate("明天", "明天下午两点开会", "九点还书"))
        assertNull(MessageTime.continuationDate(null, "昨晚八点开会", "九点还书"))
    }

    @Test fun noOnlineVenueOrCrossTaskLeak() {
        val items = parse("明天上午九点在图书馆三楼开项目讨论会，下午三点去体育馆参加体测，晚上十点前提交计算机网络实验报告到学习通")
        assertEquals(listOf("项目讨论会", "体测", "提交计算机网络实验报告"), items.map { it.title })
        assertEquals(listOf("图书馆三楼","体育馆",null), items.map { it.placeKeyword })
        assertEquals(listOf(at(33),at(39),at(46)), items.map { it.deadlineMillis })
    }
}
