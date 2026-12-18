package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScopeRegressionTest {
    private val base = LocalDate.of(2026, 12, 18).atStartOfDay(ZoneId.systemDefault())
    private fun at(hour: Long) = base.plusHours(hour).toInstant().toEpochMilli()
    private val parser = LocalTaskParser(nowMillis = { at(9) })
    private val places = listOf(PlaceEntity(1, "德旺图书馆", "图书馆", 24.0, 118.0))
    private val model by lazy {
        val path = "src/debug/assets/" + PortableIntentClassifier.ASSET_PATH
        PortableIntentClassifier.fromJson(listOf(File(path), File("app",path)).first { it.isFile }.readText())
    }
    private fun parse(text: String, tasks: List<TaskEntity> = emptyList()) = runBlocking {
        HybridTaskParseRouter(parser).parseTraced(text, "粘贴", null, tasks, places,
            referenceTimestampMillis = at(9), probe = null, assist = model, allowCloud = { false }).proposals
    }

    @Test fun noPunctuation() {
        val items = parse("明天上午九点在教学楼A301开班会下午两点去学校南门领取毕业材料晚上八点之前提交个人简历后天下午三点去校医院体检")
        assertEquals(listOf(33L,38L,44L,63L).map(::at),items.map { it.patch.deadlineMillis })
        assertEquals(listOf("教学楼A301","学校南门",null,"校医院"),items.map { it.patch.placeKeyword })
        assertTrue(items.all { it.action == ProposalAction.CREATE })
    }

    @Test fun nameAndFloorSurviveAliases() {
        val items = parse("明天上午八点半在教学楼A305参加高等数学补考，十点去图书馆三楼领取教材")
        assertEquals(listOf("高等数学补考","领取教材"),items.map { it.patch.title })
        assertEquals("图书馆三楼",items.last().patch.placeKeyword)
        assertEquals(at(34),items.last().patch.deadlineMillis)
    }

    @Test fun datesStayWithActions() {
        val items = parse("今天晚上九点之前交英语作文，明天上午十点在图书馆二楼开小组会议，下午四点去体育馆参加体测，后天早上八点到学校北门集合。")
        assertEquals(listOf(21L,34L,40L,56L).map(::at),items.map { it.patch.deadlineMillis })
        assertEquals("学校北门",items.last().patch.placeKeyword)
    }

    @Test fun unrelatedSubjectsAndHistory() {
        assertEquals("就业指导讲座",parse("隔壁班明天上午八点要参加体测，我们班不用去，不过我们班下午三点要在图书馆报告厅参加就业指导讲座。").single().patch.title)
        val report = parse("昨天的数据库实验报告我已经交过了，今天晚上十点之前还得把操作系统实验报告上传到学习通。").single()
        assertEquals(at(22),report.patch.deadlineMillis)
        assertEquals("提交操作系统实验报告",report.patch.title)
    }

    @Test fun semicolonDoesNotDetachConditionOrCorrection() {
        for (separator in listOf("；", ";")) {
            assertTrue(parse("假如明天下雨${separator}下午四点去体育馆参加体测。").none { it.action == ProposalAction.CREATE })
            val change = parse("明天下午三点的班会${separator}改到后天上午十点。")
            assertEquals(ProposalAction.NEEDS_REVIEW, change.single().action)
        }
    }

    @Test fun noExtraArrivalAndNoFakeCancel() {
        assertEquals(1,parse("明天下午三点开班会；提前十五分钟到场；携带身份证和学生证。").size)
        assertTrue(parse("原定明天的班会取消，大家不用去了").none { it.canStartNew || it.action == ProposalAction.CREATE })
        assertTrue(parse("假如明天下雨，下午四点去体育馆参加体测。").none { it.action == ProposalAction.CREATE })
    }
}
