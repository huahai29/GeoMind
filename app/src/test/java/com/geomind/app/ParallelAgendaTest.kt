package com.geomind.app

import com.geomind.app.engine.CampusNotice
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.PortableIntentClassifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ParallelAgendaTest {
    @Test fun independentActionsKeepTheirOwnEvidence() {
        for (text in listOf("周二检查电源，周五交读书笔记", "先更新通讯录，再把发票寄出",
            "今晚八点交作业，九点归还器材", "明早预约场馆，中午别忘了买药")) {
            assertEquals(text.split("，"), CampusNotice.scopedClauses(text).map { it.evidence })
        }
    }

    @Test fun avoidSplittingRequirementsOrChanges() {
        for (text in listOf("明天上午九点参加考试，提前十五分钟签到，携带身份证",
            "明天上午九点开会，改到下午三点开会", "如果上午去领书，下午再去还书",
            "明天上午九点到下午三点参加培训", "室友要交作业，下午还书")) {
            assertEquals(text, 1, CampusNotice.scopedClauses(text).size)
        }
    }

    @Test fun scopeEndsAtExplicitDateOrParagraph() {
        val a = CampusNotice.scopedClauses("明天上午九点登记车牌，下午三点送还相机，后天上午八点归还器材")
        assertEquals(listOf(null, "明天", null), a.map { it.dateContext })
        assertNull(CampusNotice.scopedClauses("明天上午九点登记车牌。下午三点送还相机").last().dateContext)
    }

    @Test fun compactImperativeRequiresContext() {
        val parser = com.geomind.app.engine.LocalTaskParser()
        fun parse(text: String) = parser.parse(text, "粘贴", null, emptyList(), emptyList())
        assertTrue(parse("先更新通讯录，再把发票寄出").any { it.patch.title == "更新通讯录" && it.patch.deadlineMillis == null })
        assertTrue(parse("先更新通讯录").isEmpty())
        assertTrue(parse("先更新通讯录了吗？下午去还书").none { it.patch.title == "更新通讯录" })
    }

    @Test fun realModelKeepsTwoSeparateActions() = runBlocking {
        val path = "src/debug/assets/" + PortableIntentClassifier.ASSET_PATH
        val model = PortableIntentClassifier.fromJson(listOf(File(path), File("app", path)).first { it.isFile }.readText())
        assertEquals(0.425, model.threshold, 1e-12)
        val items = HybridTaskParseRouter().parseTraced("下午修订预算，晚上交周记", "粘贴", null,
            emptyList(), emptyList(), probe = null, assist = model, allowCloud = { false }).proposals
        assertEquals(setOf("下午修订预算","晚上交周记"), items.map { it.evidenceQuote }.toSet())
    }
}
