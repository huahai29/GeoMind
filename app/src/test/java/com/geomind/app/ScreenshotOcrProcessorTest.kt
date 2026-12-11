package com.geomind.app

import com.geomind.app.engine.MessageTimeConfidence
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.engine.OcrChatTextProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Phase 2B 截屏批量离线 OCR 清洗、9 张上限与聊天时间戳解耦单元测试
 */
class ScreenshotOcrProcessorTest {

    @Test
    fun testBatchLimitEnforcesMaxNineScreenshots() {
        val nine = (1..9).map { "img_$it" }
        val exactOutcome = OcrBatchLimitPolicy.enforceLimit(nine)
        assertEquals(9, exactOutcome.accepted.size)
        assertEquals(0, exactOutcome.truncatedCount)
        assertFalse(exactOutcome.wasTruncated)

        val twelve = (1..12).map { "img_$it" }
        val truncatedOutcome = OcrBatchLimitPolicy.enforceLimit(twelve)
        assertEquals(9, truncatedOutcome.accepted.size)
        assertEquals(3, truncatedOutcome.truncatedCount)
        assertTrue(truncatedOutcome.wasTruncated)
        assertEquals("img_9", truncatedOutcome.accepted.last())
    }

    @Test
    fun testStatusBarNoiseStrippedAndExplicitChatHeaderExtracted() {
        val rawOcrLines = listOf(
            "18:30",
            "5G",
            "中国移动",
            "96%",
            "2026年12月11日 18:05",
            "班长-张同学",
            "明天上午的大物实验改到实验楼B301，预习报告照常带。"
        )
        val result = OcrChatTextProcessor.cleanAndExtract(rawOcrLines, referenceYear = 2026)

        assertEquals(MessageTimeConfidence.EXACT_CHAT_HEADER, result.timeConfidence)
        assertNotNull(result.extractedMessageTimestampMillis)
        assertFalse(result.cleanedText.contains("中国移动"))
        assertFalse(result.cleanedText.contains("96%"))
        assertFalse(result.cleanedText.contains("18:30"))
        assertTrue(result.cleanedText.contains("实验楼B301"))

        val cal = Calendar.getInstance().apply { timeInMillis = result.extractedMessageTimestampMillis!! }
        assertEquals(2026, cal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
        assertEquals(11, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(18, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(5, cal.get(Calendar.MINUTE))
    }

    @Test
    fun testRelativeOrBareClockHeaderStaysUnknownMessageTime() {
        val relativeHeaderLines = listOf(
            "18:45",
            "Wi-Fi",
            "昨天 21:15",
            "明天上午10点体测改在体育馆二楼，必带校园卡"
        )
        val result = OcrChatTextProcessor.cleanAndExtract(relativeHeaderLines, referenceYear = 2026)

        assertEquals(MessageTimeConfidence.UNKNOWN, result.timeConfidence)
        assertNull(result.extractedMessageTimestampMillis)
        assertTrue(result.cleanedText.contains("体育馆二楼"))
    }
}
