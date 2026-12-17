package com.geomind.app

import com.geomind.app.engine.CompletionFragment
import com.geomind.app.engine.TaskPatch
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CompletionFragmentTest {
    private val day = LocalDateTime.of(2026, 12, 17, 14, 0)
    private val zone = ZoneId.systemDefault()
    private val sentAt = day.atZone(zone).toInstant().toEpochMilli()

    @Test fun extractsOnlyExplicitFields() {
        assertEquals(
            TaskPatch(placeKeyword = "学武楼 B203", detailAppend = "每组记得携带纸质报告"),
            CompletionFragment.parse("地点在学武楼 B203，每组记得携带纸质报告。", sentAt)
        )
        assertEquals(TaskPatch(detailAppend = "记得带学生证"), CompletionFragment.parse("记得带学生证", sentAt))
        assertEquals(TaskPatch(placeKeyword = "B203"), CompletionFragment.parse("地点：B203", sentAt))
    }

    @Test fun resolvesExplicitDayAndClockRelativeToMessage() {
        val expected = day.plusDays(1).withHour(15).atZone(zone).toInstant().toEpochMilli()
        assertEquals(TaskPatch(deadlineMillis = expected), CompletionFragment.parse("时间是明天下午三点", sentAt))
    }

    @Test fun leavesUncertainChangesAndUnrelatedClausesToExistingParser() {
        listOf(
            "地点改为学武楼 B203", "地点在 B203 或 B204", "地点可能在学武楼", "地点在B203？",
            "答辩地点在B203", "地点在B203，另有班会", "地点在B203，地点在B204", "地点在B203，取消会议",
            "时间是下午三点", "明天三点", "今天12:00", "明天15:00-16:00", "不用携带报告", "地点待定",
            "带你去图书馆", "请带队开会"
        ).forEach { assertNull(it, CompletionFragment.parse(it, sentAt)) }
    }
}
