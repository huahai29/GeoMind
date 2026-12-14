package com.geomind.app

import com.geomind.app.engine.*
import org.junit.Assert.*
import org.junit.Test

class LongScreenshotTest {
    @Test fun coverTallImageRemoveDuplicateOverlapAndKeepBodyTime() {
        val tiles = OcrTiles.slices(12000)
        assertEquals(11999, tiles.last().last)
        assertTrue(tiles.zipWithNext().all { (a,b) -> a.last + 1 - b.first == 192 })
        val rows = listOf(OcrRow("09:15", 14, 10, 32, 0), OcrRow("班会", 1800, 10, 42, 0),
            OcrRow("班会", 1802, 10, 41, 1728), OcrRow("14:30", 1899, 50, 32, 1728))
        val segment = OcrChatTextProcessor.cleanAndExtract(OcrTiles.merged(rows, 1080), located = true)
        assertEquals("班会 14:30", segment.single().cleanedText)
    }

    @Test fun qqPreviewSignalsAndReviewSummary() {
        val config = NotificationWhitelistConfig(enabledAppIds = setOf("qq"),
            followedConversations = mapOf(FollowedChatApp.QQ to setOf(FollowedConversation("班级通知群", ConversationMatch.EXACT))))
        fun extract(text: String) = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput("com.tencent.mobileqq", "班级通知群", text, null), config)!!
        // 按报告的长度和结尾构造，不包含真实聊天内容。
        val ending = "确保个人信息准确无误"
        val clipped = "请核实报名表中的信息".repeat(18).take(150 - ending.length) + ending
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, extract(clipped).outcome)
        val full = "明天14:30地点思明楼大厅请参加班会".padEnd(120, '好')
        assertEquals(ExtractionOutcome.COMPLETE_BODY, extract(full).outcome)
        assertFalse(extract(full).possiblePreview)
        assertTrue(extract("请报名".repeat(50)).possiblePreview)
        val review = ParsedProposalItem(ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), changeSummary = " ",
            evidenceQuote = "", sourceApp = "截图", sourceTimestampMillis = null)
        assertTrue(review.reviewSummary.isNotBlank())
    }
}
