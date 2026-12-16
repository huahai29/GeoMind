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
        assertNotNull(unknown.patch.deadlineMillis)
        assertFalse(unknown.canChooseDeadline)
        assertEquals(ProposalAction.UPDATE, unknown.pendingAction)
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
        assertEquals(at(13, 12), preview) // 保留原先提前 3 小时的偏移量
        assertEquals(preview, TaskUpdateEngine.applyProposalUpdate(math, change, emptyList(), now).updatedTask.remindAtMillis)
    }

    @Test fun courseRequirementsDoNotChangeTheEventIdentityOrCategory() {
        val original = "大物实验明天上午9点在实验楼B301上课，记得带预习报告"
        val move = "大物实验从明天上午9点推迟至上午10点半"
        val initial = parse(original)
        assertEquals("大物实验", initial.patch.title)
        assertEquals(TaskCategory.CLASS_VENUE, initial.patch.category)
        assertTrue(initial.patch.detailAppend.orEmpty().contains("预习报告"))
        val legacy = TaskEntity(5, "大物实验课（实验楼B301）", category = TaskCategory.STUDY,
            sourceType = SourceType.NOTIFICATION, sourceTimestampMillis = now - 1,
            placeKeyword = "实验楼B301", deadlineMillis = at(13, 9))
        val updated = parse(move, legacy)
        assertEquals(ProposalAction.UPDATE, updated.action)
        assertEquals(legacy, updated.targetTask)
        assertEquals(TaskCategory.CLASS_VENUE, TaskUpdateEngine.applyProposalUpdate(legacy, updated, emptyList(), now).updatedTask.category)

        val combined = parse("$original；$move")
        assertEquals(ProposalAction.CREATE, combined.action)
        assertEquals(at(13, 10, 30), combined.patch.deadlineMillis)
        assertEquals("实验楼B301", combined.patch.placeKeyword)
        assertTrue(combined.patch.detailAppend.orEmpty().contains("预习报告"))
        val outOfOrder = listOf(parse(move).copy(sourceTimestampMillis = now + 60_000), initial).distinctProposals().single()
        assertEquals(at(13, 10, 30), outOfOrder.patch.deadlineMillis)
        assertEquals(2, parser.parse("$original；大物实验后天上午9点再开一场", "测试", now, emptyList(), emptyList()).size)
    }

    @Test fun datedPasteAndTrainingAnnouncementsKeepIndependentDatesAndCleanTitles() {
        val text = "12月10日 班长：年级大会明天上午9点举行\n12月11日 学委：@全体成员 明天上午10点半在图书馆参加志愿服务培训会"
        val items = parser.parsePastedText(text, "粘贴", now, emptyList(), emptyList())
        assertEquals(listOf("年级大会", "志愿服务培训会"), items.map { it.patch.title })
        assertEquals(listOf(at(11, 9), at(12, 10, 30)), items.map { it.patch.deadlineMillis })
        assertTrue(items.all { it.sourceTimestampMillis == null })
        assertEquals(2, parser.parse("班会明天下午2点；另外志愿服务培训会后天10点", "测试", now,
            emptyList(), emptyList()).size)
    }

    @Test fun lockerMoveCanUpdateAnExistingPackageOrCreateANewOne() {
        val notice = "快递已换柜至7号楼丰巢柜，新取件码：K9-3-518，超18小时收费"
        val first = TaskEntity(1, "2号楼丰巢柜取快递", "取件码：A1-2-345 | 备注：纸箱", TaskCategory.DELIVERY,
            placeKeyword = "2号楼丰巢柜", sourceTimestampMillis = now - 1)
        val second = first.copy(id = 2, detail = "取件码：B1-2-345")
        val fresh = parse(notice)
        assertEquals(ProposalAction.CREATE, fresh.action)
        assertEquals("7号楼丰巢柜取快递", fresh.patch.title)
        assertEquals("取件码：K9-3-518 · 超18小时收费", fresh.patch.detailAppend)

        val selected = parse(notice, first)
        assertEquals(ProposalAction.UPDATE, selected.action)
        assertEquals("取件码：K9-3-518", selected.patch.detailReplace)
        assertEquals("7号楼丰巢柜", selected.patch.placeKeyword)
        assertEquals("7号楼丰巢柜取快递", selected.patch.title)
        val applied = TaskUpdateEngine.applyProposalUpdate(first, selected, emptyList(), now).updatedTask
        assertTrue(applied.detail.contains("K9-3-518") && applied.detail.contains("纸箱"))
        assertFalse(applied.detail.contains("A1-2-345"))

        val ambiguous = parse(notice, first, second)
        assertEquals(ProposalAction.NEEDS_REVIEW, ambiguous.action)
        assertEquals(listOf(first, second), ambiguous.candidates)
        assertTrue(ambiguous.canCreateDelivery)
        assertEquals(second, parser.selectCandidate(ambiguous, second, emptyList()).targetTask)
        assertEquals(first, parse("快递换柜至7号楼丰巢柜，原取件码：A1-2-345，新取件码：K9-3-518", first, second).targetTask)
        val warningOnly = parse("7号楼丰巢柜取件码：K9-3-518，超18小时收费", first)
        assertNull(warningOnly.targetTask)
        assertTrue(warningOnly.canCreateDelivery)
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
        // 步行 19 分钟、1 分钟后截止：到达时已迟 18 分钟，另需 4 分钟办理。
        assertEquals(18, plan.stops.first().legWalkMinutes - 1)
        assertEquals("预计办完时超过截止 22 分钟", plan.stops.first().closeWarning)
        assertEquals("预计办完时超过截止 26 分钟", plan.stops.last().closeWarning)
        assertEquals(0, plan.stops.last().legWalkMinutes)
        assertEquals(0, plan.stops.last().legDistanceMeters)
        assertEquals(RouteDistanceSource.AMAP_WALK_ROADNET, plan.distanceSource)
    }
}
