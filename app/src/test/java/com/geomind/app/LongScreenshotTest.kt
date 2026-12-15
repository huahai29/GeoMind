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

    @Test fun widthFirstSizingDoesNotShrinkAnOrdinaryLongScreenshot() {
        assertEquals(1080 to 12000, OcrRasterBudget.targetSize(1080, 12000))
        assertEquals(1, OcrRasterBudget.sampleSize(1080, 12000))
        val huge = OcrRasterBudget.targetSize(2160, 24000)
        assertTrue(huge.first.toLong() * huge.second <= OcrRasterBudget.MAX_PIXELS)
        assertEquals(2, OcrRasterBudget.sampleSize(2160, 24000))
        val extreme = OcrRasterBudget.targetSize(1, Int.MAX_VALUE)
        assertTrue(extreme.first.toLong() * extreme.second <= OcrRasterBudget.MAX_PIXELS)
    }

    @Test fun croppedMessageClockNearTopIsNotAlwaysStatusBar() {
        val rows = listOf(
            OcrRow("09:15", 12, 14, 24, 0),
            OcrRow("5G", 14, 920, 22, 0),
            OcrRow("活动时间", 34, 300, 24, 0),
            OcrRow("14:30", 56, 412, 27, 0),
            OcrRow("地点：思明楼大厅", 89, 295, 28, 0)
        )
        val segment = OcrChatTextProcessor.cleanAndExtract(OcrTiles.merged(rows, 1080), located = true)
        assertEquals("活动时间 14:30\n地点：思明楼大厅", segment.single().cleanedText)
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
        val dateAndPlace = "12月18日请在实验楼参加班会"
        val completeAtCap = (dateAndPlace + "请核实本次报名资料".repeat(18)).take(150 - ending.length) + ending
        assertEquals(150, completeAtCap.length)
        assertEquals(ExtractionOutcome.COMPLETE_BODY, extract(completeAtCap).outcome)
        assertFalse(extract(completeAtCap).possiblePreview)
        assertTrue(extract("请报名".repeat(50)).possiblePreview)
        val review = ParsedProposalItem(ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), changeSummary = " ",
            evidenceQuote = "", sourceApp = "截图", sourceTimestampMillis = null)
        assertTrue(review.reviewSummary.isNotBlank())
    }
}
