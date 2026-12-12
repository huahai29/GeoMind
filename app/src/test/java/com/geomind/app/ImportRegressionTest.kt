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

    @Test fun yearlessDatesRollForwardFromTheMessageDate() {
        val nextYear = LocalDateTime.of(2027, 1, 2, 15, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(nextYear, parse("班会改到1月2日下午3点").patch.deadlineMillis)
        assertEquals(at(12, 15), parse("班会改到12月12日下午3点").patch.deadlineMillis)
        val unknown = parser.parse("班会改到1月2日下午3点", "测试", null, emptyList(), emptyList()).single()
        assertEquals(ProposalAction.NEEDS_REVIEW, unknown.action)
        assertNull(unknown.patch.deadlineMillis)
        assertTrue(unknown.canChooseDeadline)
        val reviewed = unknown.withReviewedDeadline(nextYear)
        assertEquals(ProposalAction.CREATE, reviewed.action)
        assertEquals("班会", reviewed.patch.title)
        assertEquals(nextYear, reviewed.patch.deadlineMillis)
    }

    @Test fun rescheduleWordingUsesTheNewTimeAndPreservesTheOriginalDate() {
        val physics = math.copy(title = "物理实验", category = TaskCategory.CLASS_VENUE, deadlineMillis = at(13, 14))
        for (word in listOf("改到", "推迟至", "更改为", "改期至", "调整至", "统一改为", "提前至", "变为")) {
            val original = if (word == "变为") "由" else "从"
            val item = parse("物理实验${original}明天下午2点${word}下午4点", physics)
            assertEquals(word, ProposalAction.UPDATE, item.action)
            assertEquals(word, at(13, 16), item.patch.deadlineMillis)
        }
        val ambiguous = parse("物理实验调整至明天下午3点或4点", physics)
        assertEquals(ProposalAction.NEEDS_REVIEW, ambiguous.action)
        assertNull(ambiguous.patch.deadlineMillis)
        val reviewed = ambiguous.withReviewedDeadline(at(13, 16))
        assertEquals(ProposalAction.UPDATE, reviewed.action)
        assertEquals(physics, reviewed.targetTask)
        assertEquals(at(13, 16), reviewed.patch.deadlineMillis)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("物理实验明天下午2点或4点", physics).action)
    }

    @Test fun similarCourseNamesRequireAnExactSubjectForAutomaticMatching() {
        val physics = math.copy(title = "物理实验", category = TaskCategory.CLASS_VENUE)
        val quantum = physics.copy(id = 2, title = "量子物理实验")
        val text = "量子物理实验改到明天下午3点"
        assertEquals(ProposalAction.NEEDS_REVIEW, parse(text, physics).action)
        assertNull(parse(text, physics).targetTask)
        assertEquals(quantum, parse(text, physics, quantum).targetTask)
        assertEquals(physics, parse("物理实验课改到明天下午3点", physics, quantum).targetTask)
        assertNull(parse("物理实验（第二组）改到明天下午3点", physics).targetTask)
        val legacy = physics.copy(title = "物理实验（三教204）", placeKeyword = "实验楼B301")
        assertEquals(legacy, parse("物理实验改到明天下午3点", legacy).targetTask)
        assertNull(parse("物理实验变为四人小组", physics).patch.placeKeyword)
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

    @Test fun cancellationScopePreservesTasksAndReminders() {
        val meeting = math.copy(title = "班会", category = TaskCategory.LIFE)
        val signIn = parse("班会取消签到要求", meeting)
        assertEquals(ProposalAction.UPDATE, signIn.action)
        assertEquals("最新要求：无需签到", signIn.patch.detailAppend)
        val result = TaskUpdateEngine.applyProposalUpdate(meeting, signIn, emptyList(), now)
        assertFalse(result.updatedTask.isCompleted)
        assertEquals(meeting.remindAtMillis, result.updatedTask.remindAtMillis)
        assertTrue(result.shouldScheduleNewAlarm)
        assertEquals("最新要求：无需携带实验材料", parse("班会取消携带实验材料要求", meeting).patch.detailAppend)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("高数作业取消延期，仍按原计划提交", math).action)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("班会签到要求取消", meeting).action)
        assertFalse(parse("高数作业取消延期，仍按原计划提交", math).canChooseDeadline)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("班会暂未取消", meeting).action)
        assertEquals(ProposalAction.NEEDS_REVIEW, parse("英语课取消").action)
        val english = meeting.copy(id = 2, title = "英语课")
        assertEquals(ProposalAction.CANCEL, parse("英语课取消", english).action)
        assertEquals(ProposalAction.CANCEL, parse("取消英语课", english).action)
        assertEquals(ProposalAction.CANCEL, parse("英语课停课", english).action)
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
