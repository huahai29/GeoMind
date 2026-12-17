package com.geomind.app

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.AlarmGateway
import com.geomind.app.engine.AlarmRescheduleCoordinator
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PrivacyMasker
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.ReminderDropReason
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.TaskPatch
import com.geomind.app.engine.TaskUpdateEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 1 核心引擎与闹钟/更新守卫单元测试：
 * 1. 全请求统一隐私脱敏与还原
 * 2. 多事项拆分 + 增量 Patch + 防旧截图倒覆盖
 * 3. 自选待办 + 下一站纯本地离线顺路排序
 * 4. 提醒投递前 DB 二次校验（改期/完成/删除防误响，通知内容读 Room 最新教室）
 * 5. 只改教室保留原提醒时间并按新版本重挂闹钟
 * 6. 开机与精确闹钟权限关闭/恢复统一重排
 * 7. 成对地点绑定（仅改时间保留原地点 / 改到未建档楼清除旧绑定并移出当次路线）
 * 8. 取件码 detail_replace 局部替换并保留柜号；未知消息时间保留原可信时间戳
 */
class GeoMindCoreTest {

    @Test
    fun pendingTimeProposalRequiresReviewAfterRoomChangesAndPreservesNewPlace() {
        val now = 1_797_000_000_000L
        val old = TaskEntity(id = 1, title = "物理实验", placeKeyword = "三教204", sourceTimestampMillis = now - 1000)
        val changePlace = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = old,
            patch = TaskPatch(placeKeyword = "实验楼B301"),
            evidenceQuote = "改到实验楼B301",
            sourceApp = "QQ",
            sourceTimestampMillis = now
        )
        val deadline = now + 3600_000L
        val changeTime = changePlace.copy(
            patch = TaskPatch(deadlineMillis = deadline),
            evidenceQuote = "推迟一小时",
            sourceTimestampMillis = now + 1000
        )
        val v2 = TaskUpdateEngine.applyProposalUpdate(old, changePlace, emptyList(), now).updatedTask
        val refreshed = TaskUpdateEngine.reviewProposal(changeTime, v2)
        assertTrue(refreshed !== changeTime)
        assertEquals(v2, refreshed.targetTask)
        assertTrue(TaskUpdateEngine.reviewProposal(refreshed, v2) === refreshed)
        val v3 = TaskUpdateEngine.applyProposalUpdate(v2, refreshed, emptyList(), now + 1000).updatedTask
        assertEquals(3, v3.version)
        assertEquals("实验楼B301", v3.placeKeyword)
        assertEquals(deadline, v3.deadlineMillis)
        assertEquals(ProposalAction.STALE_SOURCE, TaskUpdateEngine.reviewProposal(changePlace, v3).action)
    }

    @Test
    fun timeChangeDoesNotChangeThePlaceAndUnknownDateDoesNotOverwriteTime() {
        val original = TaskEntity(
            id = 1, title = "物理实验", placeKeyword = "三教204", placeId = 12,
            sourceTimestampMillis = 1_797_000_000_000L
        )
        val parser = LocalTaskParser()
        val text = "物理实验改到明天下午三点"
        val timed = parser.parse(text, "QQ", original.sourceTimestampMillis, listOf(original), emptyList()).single()
        assertEquals(ProposalAction.UPDATE, timed.action)
        assertNull(timed.patch.placeKeyword)
        assertTrue(timed.patch.deadlineMillis != null)
        val untimed = parser.parse(text, "粘贴", null, listOf(original), emptyList()).single()
        assertNull(untimed.patch.placeKeyword)
        assertNull(untimed.patch.deadlineMillis)
        assertNull(untimed.sourceTimestampMillis)
        assertTrue(untimed.timeUncertain)
    }

    @Test
    fun testFullRequestMaskingAndRestore() {
        val masker = PrivacyMasker()
        val oldTask = TaskEntity(
            id = 42L,
            title = "东区菜鸟驿站取快递",
            detail = "取件码：3-2-104，联系13812345678",
            category = TaskCategory.DELIVERY
        )
        val bundle = masker.buildMaskedBundle(
            rawText = "您的包裹取件码3-2-104已滞留，联系13812345678",
            activeTasks = listOf(oldTask)
        )

        assertFalse(bundle.maskedText.contains("13812345678"))
        assertFalse(bundle.maskedText.contains("3-2-104"))
        assertFalse(bundle.candidates.first().maskedDetail.contains("3-2-104"))
        assertEquals("T1", bundle.candidates.first().tempId)
        assertEquals(42L, bundle.session.resolveTaskId("T1"))
        assertTrue(bundle.session.restore(bundle.maskedText).contains("3-2-104"))
    }

    @Test
    fun testMultiItemParseWithPatchAndStaleGuard() {
        val parser = LocalTaskParser()
        val now = 1_796_970_000_000L
        val existingClass = TaskEntity(
            id = 1L,
            title = "大物实验课",
            detail = "需携带纸质预习报告",
            category = TaskCategory.CLASS_VENUE,
            placeKeyword = "三教204",
            deadlineMillis = now + 86_400_000L,
            sourceTimestampMillis = now
        )

        val mixedMsg = "明天上午的大物实验改到实验楼B301；另外体测补测明天下午4点在南区操场，必带校园卡"
        val items = parser.parse(mixedMsg, "QQ群", now + 60_000L, listOf(existingClass), emptyList())
        assertEquals(2, items.size)
        assertEquals(ProposalAction.UPDATE, items[0].action)
        assertEquals("实验楼B301", items[0].patch.placeKeyword)
        assertNull(items[0].patch.deadlineMillis)
        assertEquals(ProposalAction.CREATE, items[1].action)

        val staleItems = parser.parse(
            rawText = "大物实验课仍在三教204上课",
            sourceApp = "旧截屏",
            messageTimestampMillis = now - 3600_000L,
            activeTasks = listOf(existingClass.copy(placeKeyword = "实验楼B301")),
            knownPlaces = emptyList()
        )
        assertEquals(1, staleItems.size)
        assertEquals(ProposalAction.STALE_SOURCE, staleItems[0].action)
    }

    @Test
    fun testSelectiveMultiStopRouteDetourCalculation() {
        val engine = RouteDetourEngine()
        val pPrint = PlaceEntity(id = 1, name = "打印店", latitude = 34.2459, longitude = 108.9136, closeHour = 21)
        val pExpress = PlaceEntity(id = 2, name = "东区菜鸟驿站", latitude = 34.2466, longitude = 108.9148, closeHour = 21)
        val pDorm = PlaceEntity(id = 3, name = "南区宿舍", latitude = 34.2485, longitude = 108.9162, isCommonDestination = true)

        val t1 = TaskEntity(id = 10, title = "打印报告", placeId = 1, placeKeyword = "打印店")
        val t2 = TaskEntity(id = 11, title = "取快递", placeId = 2, placeKeyword = "东区菜鸟驿站")

        val result = engine.planRoute(
            start = GeoPoint("三教", 34.2452, 108.9125),
            selectedTasks = listOf(t2, t1),
            placeMap = mapOf(1L to pPrint, 2L to pExpress, 3L to pDorm),
            destination = pDorm
        )

        assertEquals(2, result.stops.size)
        assertEquals("打印店", result.stops[0].place.name)
        assertEquals("东区菜鸟驿站", result.stops[1].place.name)
        assertTrue((result.detourMinutes ?: -1) >= 0)
    }

    @Test
    fun testClassroomOnlyUpdateKeepsReminderTimeRebindsAlarmWithNewVersionAndReadsRoom() {
        val now = 1_796_970_000_000L
        val originalRemindAt = now + 10 * 60_000L
        val originalDeadline = now + 20 * 60_000L
        val placeOld = PlaceEntity(id = 1, name = "三教204", latitude = 34.2452, longitude = 108.9125)
        val placeNew = PlaceEntity(id = 2, name = "实验楼B301", latitude = 34.2439, longitude = 108.9154)

        val oldTask = TaskEntity(
            id = 7L,
            title = "大物实验课",
            detail = "需携带纸质预习报告",
            category = TaskCategory.CLASS_VENUE,
            deadlineMillis = originalDeadline,
            remindAtMillis = originalRemindAt,
            alarmRequestCode = 7001,
            placeId = placeOld.id,
            placeKeyword = placeOld.name,
            version = 1,
            sourceTimestampMillis = now - 60_000L
        )

        val classroomOnlyProposal = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = oldTask,
            patch = TaskPatch(placeKeyword = "实验楼B301", deadlineMillis = null),
            evidenceQuote = "今天的大物实验改到实验楼B301",
            sourceApp = "QQ群",
            sourceTimestampMillis = now
        )

        val updateResult = TaskUpdateEngine.applyProposalUpdate(
            old = oldTask,
            proposal = classroomOnlyProposal,
            knownPlaces = listOf(placeOld, placeNew),
            nowMillis = now
        )

        // 1. 只改教室：保留原 remindAtMillis（绝不改成 1 分钟后误响），版本号递增，并按新版本重挂闹钟
        val updated = updateResult.updatedTask
        assertEquals(2, updated.version)
        assertEquals(originalRemindAt, updated.remindAtMillis)
        assertEquals(originalDeadline, updated.deadlineMillis)
        assertEquals(placeNew.id, updated.placeId)
        assertEquals("实验楼B301", updated.placeKeyword)
        assertTrue(updateResult.shouldCancelOldAlarm)
        assertTrue(updateResult.shouldScheduleNewAlarm)
        assertNotEquals(oldTask.alarmRequestCode, updated.alarmRequestCode)

        // 2. 旧闹钟即便进入投递流程，也会因 version 不匹配被丢弃
        val oldAlarmDecision = ReminderDeliveryGuard.evaluate(
            payload = ScheduledReminderPayload(
                taskId = oldTask.id,
                expectedVersion = oldTask.version,
                expectedRemindAtMillis = oldTask.remindAtMillis!!,
                expectedRequestCode = oldTask.alarmRequestCode
            ),
            currentTask = updated
        )
        assertEquals(ReminderDeliveryDecision.Drop(ReminderDropReason.VERSION_MISMATCH), oldAlarmDecision)

        // 3. 新版本重挂的闹钟到原定时间触发，校验通过且通知正文从 Room 读取新教室
        val newAlarmDecision = ReminderDeliveryGuard.evaluate(
            payload = ScheduledReminderPayload(
                taskId = updated.id,
                expectedVersion = updated.version,
                expectedRemindAtMillis = updated.remindAtMillis!!,
                expectedRequestCode = updated.alarmRequestCode
            ),
            currentTask = updated
        )
        assertTrue(newAlarmDecision is ReminderDeliveryDecision.Deliver)
        val deliver = newAlarmDecision as ReminderDeliveryDecision.Deliver
        assertTrue(deliver.detail.contains("实验楼B301"))
        assertTrue(deliver.detail.contains("需携带纸质预习报告"))
    }

    @Test
    fun testReminderDeliveryGuardDropsAfterCompleteOrDelete() {
        val now = 1_796_970_000_000L
        val task = TaskEntity(
            id = 9L,
            title = "交实验报告",
            remindAtMillis = now + 5 * 60_000L,
            alarmRequestCode = 9001,
            version = 1
        )
        val payload = ScheduledReminderPayload(9L, 1, task.remindAtMillis!!, 9001)

        assertEquals(
            ReminderDeliveryDecision.Drop(ReminderDropReason.TASK_COMPLETED),
            ReminderDeliveryGuard.evaluate(payload, task.copy(isCompleted = true))
        )
        assertEquals(
            ReminderDeliveryDecision.Drop(ReminderDropReason.TASK_DELETED),
            ReminderDeliveryGuard.evaluate(payload, null)
        )
    }

    @Test
    fun testBootAndExactAlarmPermissionRescheduleCoordinator() {
        val now = 1_796_970_000_000L
        val futureActive = TaskEntity(id = 1L, title = "未来待办", remindAtMillis = now + 15 * 60_000L, alarmRequestCode = 101)
        val expiredActive = TaskEntity(id = 2L, title = "已过期", remindAtMillis = now - 60_000L, alarmRequestCode = 102)
        val completedFuture = TaskEntity(id = 3L, title = "已完成", remindAtMillis = now + 15 * 60_000L, isCompleted = true, alarmRequestCode = 103)

        class FakeAlarmGateway(var exactAllowed: Boolean) : AlarmGateway {
            val exactScheduled = mutableListOf<Long>()
            val inexactScheduled = mutableListOf<Long>()
            override fun canScheduleExactAlarms(): Boolean = exactAllowed
            override fun scheduleExact(task: TaskEntity) { exactScheduled.add(task.id) }
            override fun scheduleInexact(task: TaskEntity) { inexactScheduled.add(task.id) }
            override fun cancel(alarmRequestCode: Int, taskId: Long) = Unit
        }

        // 场景 A：权限关闭时重启恢复 -> 未明确选择普通提醒之前不得静默降级
        val deniedGateway = FakeAlarmGateway(exactAllowed = false)
        val reportDenied = AlarmRescheduleCoordinator.rescheduleAllActiveReminders(
            tasks = listOf(futureActive, expiredActive, completedFuture),
            nowMillis = now,
            gateway = deniedGateway
        )
        assertFalse(reportDenied.exactPermissionGranted)
        assertEquals(emptyList<Long>(), deniedGateway.exactScheduled)
        assertTrue(deniedGateway.inexactScheduled.isEmpty())
        assertEquals(listOf(1L, 2L, 3L), reportDenied.skippedTaskIds)
        val optedIn = AlarmRescheduleCoordinator.rescheduleAllActiveReminders(
            listOf(futureActive, expiredActive, completedFuture), now, deniedGateway, ordinaryAccepted = true
        )
        assertEquals(listOf(1L), deniedGateway.inexactScheduled)
        assertEquals(listOf(2L, 3L), optedIn.skippedTaskIds)

        // 场景 B：权限重新开启后共用同一套重排逻辑 -> 恢复为精确闹钟
        val grantedGateway = FakeAlarmGateway(exactAllowed = true)
        val reportGranted = AlarmRescheduleCoordinator.rescheduleAllActiveReminders(
            tasks = listOf(futureActive, expiredActive, completedFuture),
            nowMillis = now,
            gateway = grantedGateway
        )
        assertTrue(reportGranted.exactPermissionGranted)
        assertEquals(listOf(1L), grantedGateway.exactScheduled)
        assertEquals(emptyList<Long>(), grantedGateway.inexactScheduled)
    }

    @Test
    fun testPairedPlaceBindingTimeOnlyPreservesUnmappedClearsAndUpdatesRoute() {
        val now = 1_796_970_000_000L
        val placeSanJiao = PlaceEntity(id = 1, name = "三教204", latitude = 34.2452, longitude = 108.9125)
        val placePrint = PlaceEntity(id = 2, name = "打印店", latitude = 34.2459, longitude = 108.9136)
        val placeDorm = PlaceEntity(id = 3, name = "南区宿舍", latitude = 34.2485, longitude = 108.9162, isCommonDestination = true)
        val places = listOf(placeSanJiao, placePrint, placeDorm)

        val classTask = TaskEntity(
            id = 20L,
            title = "高数习题课",
            placeId = placeSanJiao.id,
            placeKeyword = placeSanJiao.name,
            deadlineMillis = now + 4 * 3600_000L,
            remindAtMillis = now + 2 * 3600_000L,
            alarmRequestCode = 2001
        )
        val printTask = TaskEntity(
            id = 21L,
            title = "打印讲义",
            placeId = placePrint.id,
            placeKeyword = placePrint.name
        )

        // 成对用例 A：仅改时间，必须保留原地点 placeId 绑定
        val timeOnlyProposal = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = classTask,
            patch = TaskPatch(deadlineMillis = now + 6 * 3600_000L, placeKeyword = null),
            evidenceQuote = "高数习题课顺延2小时",
            sourceApp = "QQ群",
            sourceTimestampMillis = now + 1000L
        )
        val timeOnlyResult = TaskUpdateEngine.applyProposalUpdate(classTask, timeOnlyProposal, places, now)
        assertEquals(placeSanJiao.id, timeOnlyResult.updatedTask.placeId)
        assertEquals("三教204", timeOnlyResult.updatedTask.placeKeyword)
        assertFalse(timeOnlyResult.placeBindingCleared)

        // 成对用例 B：改到未建档的楼，必须清除旧 placeId 且当次顺路路线立即移除旧坐标
        val unmappedProposal = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = timeOnlyResult.updatedTask,
            patch = TaskPatch(placeKeyword = "新建创新楼502"),
            evidenceQuote = "高数习题课改到新建创新楼502",
            sourceApp = "QQ群",
            sourceTimestampMillis = now + 2000L
        )
        val unmappedResult = TaskUpdateEngine.applyProposalUpdate(timeOnlyResult.updatedTask, unmappedProposal, places, now)
        assertNull(unmappedResult.updatedTask.placeId)
        assertEquals("新建创新楼502", unmappedResult.updatedTask.placeKeyword)
        assertTrue(unmappedResult.placeBindingCleared)

        val route = RouteDetourEngine().planRoute(
            start = GeoPoint("图书馆", 34.2474, 108.9112),
            selectedTasks = listOf(unmappedResult.updatedTask, printTask),
            placeMap = places.associateBy { it.id },
            destination = placeDorm
        )
        assertEquals(1, route.stops.size)
        assertEquals("打印店", route.stops.first().place.name)
    }

    @Test
    fun testPickupCodeReplacePreservesLockerInfoAndUnknownMessageTimePreservesTrustedTimestamp() {
        // 1. 取件码换新：优先替换旧取件码，保留同一条详情中的柜号信息
        val merged = TaskUpdateEngine.mergeDetail(
            oldDetail = "丰巢3号柜，取件码：3-2-104",
            detailReplace = "取件码：884210",
            detailAppend = "滞留预警"
        )
        assertTrue(merged.contains("丰巢3号柜"))
        assertTrue(merged.contains("884210"))
        assertFalse(merged.contains("3-2-104"))
        assertTrue(merged.contains("滞留预警"))

        // 2. 消息时间未知时确认更新，保留目标事项原有的可信时间戳，防止后续旧消息绕过保护
        val trustedTs = 1_796_970_000_000L
        val existing = TaskEntity(
            id = 30L,
            title = "大物实验课",
            placeKeyword = "三教204",
            sourceTimestampMillis = trustedTs
        )
        val unknownTimeProposal = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = existing,
            patch = TaskPatch(placeKeyword = "实验楼B301"),
            timeUncertain = true,
            evidenceQuote = "大物实验改到实验楼B301",
            sourceApp = "相册截图(时间未知)",
            sourceTimestampMillis = null
        )
        val afterConfirm = TaskUpdateEngine.applyProposalUpdate(
            old = existing,
            proposal = unknownTimeProposal,
            knownPlaces = emptyList(),
            nowMillis = trustedTs + 3600_000L
        ).updatedTask

        assertEquals(trustedTs, afterConfirm.sourceTimestampMillis)

        // 后续再来一条早于 trustedTs 的旧消息，依然被 STALE_SOURCE 拦截
        val staleCheck = LocalTaskParser().parse(
            rawText = "大物实验课仍在三教204上课",
            sourceApp = "旧消息",
            messageTimestampMillis = trustedTs - 10_000L,
            activeTasks = listOf(afterConfirm),
            knownPlaces = emptyList()
        )
        assertEquals(1, staleCheck.size)
        assertEquals(ProposalAction.STALE_SOURCE, staleCheck.first().action)
    }

    @Test
    fun testOptInAlarmRemainsNullOnUpdateUnlessUserEnablesAndCancelOnDisable() {
        val now = 1_796_970_000_000L
        val taskWithoutAlarm = TaskEntity(
            id = 40L,
            title = "高数作业",
            deadlineMillis = now + 10 * 3600_000L,
            remindAtMillis = null,
            alarmRequestCode = 4001,
            version = 1
        )
        val deadlineProposal = ParsedProposalItem(
            action = ProposalAction.UPDATE,
            targetTask = taskWithoutAlarm,
            patch = TaskPatch(deadlineMillis = now + 24 * 3600_000L),
            evidenceQuote = "高数作业延期到明晚",
            sourceApp = "QQ群",
            sourceTimestampMillis = now
        )

        // 1. 原事项未开闹钟时，改期后仍保持不设闹钟（绝不擅自帮用户开闹钟）
        val resNoAlarm = TaskUpdateEngine.applyProposalUpdate(
            old = taskWithoutAlarm,
            proposal = deadlineProposal,
            knownPlaces = emptyList(),
            nowMillis = now
        )
        assertNull(resNoAlarm.updatedTask.remindAtMillis)
        assertFalse(resNoAlarm.shouldScheduleNewAlarm)

        // 2. 用户在弹窗中主动关闭已有闹钟：必须撤销旧闹钟且不挂新闹钟
        val taskWithAlarm = taskWithoutAlarm.copy(remindAtMillis = now + 3600_000L, version = 2)
        val resDisabled = TaskUpdateEngine.applyManualEdit(
            old = taskWithAlarm,
            newRemindAtMillis = null,
            knownPlaces = emptyList(),
            nowMillis = now
        )
        assertTrue(resDisabled.shouldCancelOldAlarm)
        assertFalse(resDisabled.shouldScheduleNewAlarm)
        assertNull(resDisabled.updatedTask.remindAtMillis)
    }
}
