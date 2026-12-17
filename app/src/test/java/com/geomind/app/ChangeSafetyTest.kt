package com.geomind.app

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChangeSafetyTest {
    private val parser = LocalTaskParser()
    private val zone = ZoneId.systemDefault()
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDate.of(2030, 1, day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val photo = TaskEntity(9, "拍毕业照", "穿学士服", placeId = 18, placeKeyword = "思明楼大厅",
        deadlineMillis = at(4, 15), remindAtMillis = at(4, 14, 30), version = 2,
        sourceType = SourceType.NOTIFICATION, sourceTimestampMillis = at(2, 11), sourceApp = "QQ")

    private fun parse(text: String, sent: Long? = at(2, 12), tasks: List<TaskEntity> = listOf(photo)) =
        parser.parse(text, "消息", sent, tasks, emptyList()).single()

    @Test fun clockOnlyFollowUpKeepsOriginalDayAndReminderLead() {
        val proposal = parse("毕业照改到下午四点，地点不变")
        val result = TaskUpdateEngine.applyProposalUpdate(photo, proposal, emptyList(), at(2, 12))
        assertEquals(at(4, 16), result.updatedTask.deadlineMillis)
        assertEquals(at(4, 15, 30), result.updatedTask.remindAtMillis)
        assertEquals(photo.detail, result.updatedTask.detail)
        assertEquals(photo.placeId, result.updatedTask.placeId)
        assertEquals(photo.alarmRequestCode, result.oldAlarmRequestCode)
        val old = ScheduledReminderPayload(photo.id, photo.version, photo.remindAtMillis!!, photo.alarmRequestCode)
        assertEquals(ReminderDeliveryDecision.Drop(ReminderDropReason.VERSION_MISMATCH),
            ReminderDeliveryGuard.evaluate(old, result.updatedTask))
        assertTrue(runCatching {
            TaskUpdateEngine.applyProposalUpdate(result.updatedTask, proposal, emptyList(), at(2, 12))
        }.isFailure)
    }

    @Test fun selectingOriginalAfterClockOnlyChangeUsesThatSessionDay() {
        val other = photo.copy(id = 10, deadlineMillis = at(5, 10))
        val change = parse("毕业照改到下午四点", tasks = listOf(photo, other))
        assertEquals(ProposalAction.NEEDS_REVIEW, change.action)
        assertEquals(at(5, 16), parser.selectCandidate(change, other, emptyList()).patch.deadlineMillis)
    }

    @Test fun screenshotWithUnknownSourceCannotOverwriteNewerScheduleWithoutReview() {
        val change = parse("毕业照改到2030年1月2日下午两点，地点不变", null)
        assertEquals(ProposalAction.NEEDS_REVIEW, change.action)
        assertEquals(listOf(photo), change.candidates)
        val selected = parser.selectCandidate(change, photo, emptyList())
        assertEquals(ProposalAction.UPDATE, selected.action)
        assertEquals(at(2, 14), selected.patch.deadlineMillis)
        assertEquals(photo.sourceTimestampMillis,
            TaskUpdateEngine.applyProposalUpdate(photo, selected, emptyList(), at(2, 12)).updatedTask.sourceTimestampMillis)

        val old = OcrChatTextProcessor.cleanAndExtract(
            listOf("2030年1月2日 10:00", "毕业照今天下午两点"), LocalDate.of(2030, 1, 2), zone
        ).single()
        val stale = parse(old.cleanedText, old.extractedMessageTimestampMillis)
        assertEquals(ProposalAction.STALE_SOURCE, stale.action)
        assertTrue(stale.candidates.isEmpty())
        assertNull(stale.pendingAction)
    }

    @Test fun differentInputsAfterTitleEditRetainSameOriginalAndDoNotDuplicate() {
        val notice = "毕业照明天下午三点"
        assertEquals(ProposalAction.DUPLICATE,
            parse(notice, null, listOf(photo.copy(sourceQuote = notice))).action)
        val original = "明天晚上七点开大创项目例会"
        val renamed = photo.copy(title = "大创立项复盘", sourceQuote = original)
        val pasted = parser.parsePastedText("班长：$original！", "粘贴", null, listOf(renamed), emptyList()).single()
        val ocr = OcrChatTextProcessor.cleanAndExtract(listOf("明天晚上七点 开大创项目例会")).single()
        val screenshot = parse(ocr.cleanedText, null, listOf(renamed))
        for (item in listOf(pasted, screenshot)) {
            assertEquals(ProposalAction.DUPLICATE, item.action)
            assertEquals(renamed, item.targetTask)
        }
    }

    @Test fun noFalseCancellationOrWrongRelatedTask() {
        for (text in listOf("如果毕业照取消", "听说毕业照取消了", "毕业照考虑取消")) {
            assertEquals(ProposalAction.NEEDS_REVIEW, parse(text).action)
        }
        val partial = parse("取消集合环节，拍照照常", tasks = listOf(photo.copy(title = "班会")))
        assertNull(partial.targetTask)
        assertEquals(ProposalAction.UPDATE, partial.pendingAction)
        val cancel = parse("毕业照取消").copy(patch = TaskPatch(title = "不应生效", clear = setOf(PatchField.PLACE)))
        val result = TaskUpdateEngine.applyProposalUpdate(photo, cancel, emptyList(), at(2, 12))
        assertTrue(result.updatedTask.isCompleted)
        assertEquals(photo.title, result.updatedTask.title)
        assertEquals(photo.placeId, result.updatedTask.placeId)
        assertNull(result.updatedTask.remindAtMillis)
        assertTrue(result.shouldCancelOldAlarm && !result.shouldScheduleNewAlarm)
    }

    @Test fun newSessionAndSupplementAreNotCollapsedOrAppliedSilently() {
        assertEquals(ProposalAction.CREATE, parse("毕业照周六上午十点再开一场").action)
        val supplement = parse("毕业照补充：带学生证")
        assertEquals(ProposalAction.UPDATE, supplement.action)
        assertEquals("带学生证", supplement.patch.detailAppend)
        val conflict = parse("毕业照周三下午2点")
        assertEquals(ProposalAction.NEEDS_REVIEW, conflict.action)
        assertEquals(ProposalAction.UPDATE, conflict.pendingAction)
    }

    @Test fun unanchoredRequestedDateAndPlaceholderTitlesNeedReview() {
        val request = parse("请于12月18日晚上七点半到图书馆领取扫把", sent = null, tasks = emptyList())
        assertEquals(ProposalAction.NEEDS_REVIEW, request.action)
        assertTrue(request.canChooseDeadline)
        assertTrue("年" in request.reviewSummary)
        val generic = parse("明天下午三点有活动", sent = null, tasks = emptyList())
        assertFalse(generic.canChooseDeadline)
        assertEquals(RouteDecision.NEED_CLOUD, ChangeIntent.decision(generic))
    }

    @Test fun unmatchedChangesDoNotBecomeNewTasks() {
        for (text in listOf("开会顺延到周五下午3点", "地点不变", "快递改到图书馆", "自动续费推迟到明天")) {
            val item = parse(text, tasks = emptyList())
            assertEquals(text, ProposalAction.NEEDS_REVIEW, item.action)
            assertFalse(item.canChooseDeadline)
            assertEquals(ProposalAction.UPDATE, item.pendingAction)
        }
    }

    @Test fun unknownYearAndInvalidDatesCannotBeInventedByCloud() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cloud = DeepSeekL2Parser(DeepSeekConfig("test", endpointUrl = server.url("/").toString()))
            for (date in listOf("12月18日", "2月30日", "明天")) {
                val text = "${date}晚上七点半领取证件"
                val item = JSONObject().put("action", "CREATE").put("evidence_quote", text)
                    .put("patch", JSONObject().put("title", "领取证件").put("deadline", "2045-01-01 12:00"))
                val content = JSONObject().put("items", JSONArray().put(item)).toString()
                server.enqueue(MockResponse().setBody(JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", content)))).toString()))
                val pending = HybridTaskParseRouter(l2Parser = cloud).parse(text, "截图", null,
                    listOf(photo), emptyList()).proposals.single()
                assertEquals(ProposalAction.NEEDS_REVIEW, pending.action)
                assertTrue(pending.canChooseDeadline)
                if (date == "12月18日") {
                    assertEquals(LocalDate.now(zone).withMonth(12).withDayOfMonth(18).atTime(19, 30)
                        .atZone(zone).toInstant().toEpochMilli(), pending.patch.deadlineMillis)
                } else assertNull(pending.patch.deadlineMillis)
                val request = requireNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
                assertFalse(request.body.readUtf8().contains(photo.detail))
            }
        }
    }
}
