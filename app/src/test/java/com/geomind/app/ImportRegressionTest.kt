package com.geomind.app

import com.geomind.app.data.entity.*
import com.geomind.app.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ImportRegressionTest {
    private val parser = LocalTaskParser()
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at(12, 10)
    private val math = TaskEntity(1, "高数作业", category = TaskCategory.STUDY,
        sourceTimestampMillis = now, deadlineMillis = at(12, 14), remindAtMillis = at(12, 11))
    private fun parse(text: String, vararg tasks: TaskEntity) =
        parser.parse(text, "测试", now, tasks.toList(), emptyList()).single()

    @Test fun targetTimeAndDates() {
        mapOf(
            "实验课改到下周一下午3点" to at(14, 15),
            "班会改到12月20日下午2点" to at(20, 14),
            "体测改到明天中午1点" to at(13, 13),
            "实验课改到明天下午三点半" to at(13, 15, 30),
            "实验课从下午2点改到下午4点" to at(12, 16),
            "实验课从明天下午2点改到下午4点" to at(13, 16),
            "班会调整为星期日凌晨1点" to at(13, 1),
            "班会延期至本周日晚上8点" to at(13, 20),
            "班会变更为2026年12月19日上午9点" to at(19, 9)
        ).forEach { (text, expected) ->
            val item = parse(text)
            assertEquals(text, expected, item.patch.deadlineMillis)
            assertNull(item.patch.placeKeyword)
        }
        assertTrue(parse("班会改到2020年1月2日早上8点").timeUncertain)
        assertNull(parse("班会改到下周下午3点").patch.deadlineMillis)
        assertNull(parse("班会改到2月30日下午3点").patch.deadlineMillis)
    }

    @Test fun unrelatedAndAmbiguousChangesRequireReview() {
        val other = parse("英语作业改到明天下午3点提交", math)
        assertNull(other.targetTask)
        assertEquals(ProposalAction.NEEDS_REVIEW, other.action)
        val same = parse("高数作业改到明天下午3点", math, math.copy(id = 2))
        assertEquals(2, same.candidates.size)
        assertEquals(2L, parser.selectCandidate(same, same.candidates.last(), emptyList()).targetTask?.id)
        val fuzzy = parse("高数作业改到明天上午", math)
        assertTrue(fuzzy.timeUncertain)
        assertEquals(ProposalAction.NEEDS_REVIEW, fuzzy.action)
    }

    @Test fun cancelRequiresConfirmationAndDisarms() {
        val cancel = parse("高数作业取消", math)
        assertEquals(ProposalAction.CANCEL, cancel.action)
        val result = TaskUpdateEngine.applyProposalUpdate(math, cancel, emptyList(), now)
        assertTrue(result.shouldCancelOldAlarm && result.updatedTask.isCompleted)
        assertNull(result.updatedTask.remindAtMillis)
        assertFalse(result.shouldScheduleNewAlarm)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("班会取消").action)
    }

    @Test fun parcelCodeBeforePlace() {
        val a = TaskEntity(1, "丰巢", "取件码：111111", TaskCategory.DELIVERY,
            placeKeyword = "丰巢柜", sourceTimestampMillis = now)
        val b = a.copy(id = 2, detail = "取件码：222222", placeKeyword = "东区菜鸟驿站")
        val warn = parse("快递取件码222222即将超时收费", a, b)
        assertEquals(b, warn.targetTask)
        assertNull(warn.patch.placeKeyword)
        assertNull(warn.patch.detailReplace)
        assertNotNull(warn.patch.detailAppend)
        assertNull(parse("快递取件码222222即将超时收费", a).targetTask)
        assertNull(parse("快递即将超时收费", a, b).targetTask)
        assertNull(parse("快递取件码：A1-1234").patch.placeKeyword)
        assertEquals("取件码：A1-1234", parse("快递取件码：A1-1234").patch.detailAppend)
    }

    @Test fun shortCodesAndBills() {
        listOf("快递取件码：1234", "快递验证码：12345", "班会通知，验证码1234").forEach {
            assertFalse(parse(it).maskedPreview.contains("1234"))
        }
        val bill = parse("会员自动续费将于12月20日扣费")
        assertNull(bill.patch.deadlineMillis)
        assertTrue(bill.patch.detailAppend!!.contains("2026-12-20"))
        assertNull(parse("会员自动续费即将扣费").patch.deadlineMillis)
    }

    @Test fun repeatedImportsAndPreview() {
        val item = parse("班会明天3点；班会明天3点")
        assertEquals(1, listOf(item, item.copy(sourceApp = "截图")).distinctProposals().size)
        assertTrue(TaskEntity(title = "班会", deadlineMillis = at(13, 3)).matchesImport(item))
        val change = parse("高数作业改到明天下午3点", math)
        val preview = TaskUpdateEngine.previewReminder(math, change.patch, now)
        assertEquals(at(13, 13), preview)
        assertEquals(preview, TaskUpdateEngine.applyProposalUpdate(math, change, emptyList(), now).updatedTask.remindAtMillis)
    }

    @Test fun independentMessageTimesAndDeadlines() {
        val inputs = FourFieldNotificationInput("test", null, null, null, postTimeMillis = now)
            .splitMessages(listOf("A" to now - 1, "B" to now, "C" to now + 1))
        assertEquals(listOf(now - 1, now, null), inputs.map { it.messageTimestampMillis })
        assertEquals(listOf("A", "B", "C"), inputs.map { it.messages.single() })
        assertEquals("OVERDUE", deadlineGroup(now - 1, now))
        assertEquals("URGENT", deadlineGroup(now + 86_400_000, now))
        assertEquals("WEEK", deadlineGroup(at(15, 10), now))
        assertEquals("FUTURE", deadlineGroup(at(30, 10), now))
    }

    @Test fun lateStopAndColocatedTasks() {
        val p = PlaceEntity(1, "馆", latitude = 30.1, longitude = 120.0)
        val task = math.copy(placeId = 1, deadlineMillis = now + 60_000)
        val plan = RouteDetourEngine().planRouteWithWalkMatrix(
            GeoPoint("起点", 30.0, 120.0), listOf(task, task.copy(id = 2)), mapOf(1L to p),
            walkMatrix = mapOf(RouteDetourEngine.legKey(30.0, 120.0, 30.1, 120.0) to WalkLegMetrics(1400, 19)),
            nowMillis = now
        )
        assertFalse(plan.isAllFeasible)
        assertEquals("预计迟到 18 分钟", plan.stops.first().closeWarning)
        assertEquals(0, plan.stops.last().legWalkMinutes)
        assertEquals(0, plan.stops.last().legDistanceMeters)
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, plan.distanceSource)
    }
}
