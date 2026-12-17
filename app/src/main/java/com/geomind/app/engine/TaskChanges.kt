package com.geomind.app.engine

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskCategory

sealed interface FieldChange<out T> {
    data object Keep : FieldChange<Nothing>
    data object Clear : FieldChange<Nothing>
    data class Set<T>(val value: T) : FieldChange<T>
}

internal fun <T> FieldChange<T>.applyTo(previous: T?): T? = when (this) {
    FieldChange.Keep -> previous
    FieldChange.Clear -> null
    is FieldChange.Set -> value
}

// TaskPatch 仍按旧收件箱格式保存，写入前转换成显式操作；坐标由 placeId 关联。
enum class PatchField { TITLE, DEADLINE, PLACE, PLACE_ID, DETAIL, REMINDER_OFFSET }
internal fun <T> TaskPatch.change(field: PatchField, value: T?): FieldChange<T> = when {
    field in clear -> FieldChange.Clear
    value != null -> FieldChange.Set(value)
    else -> FieldChange.Keep
}

enum class RouteDecision { IGNORE, LOCAL_CREATE, LOCAL_UPDATE, NEED_CLOUD, NEED_REVIEW }

internal object ChangeIntent {
    private val additional = Regex("推迟|延后|顺延|改期|延期|地点不变|时间不变|补充(?:通知|要求|说明)?|取消|停课|改成|换成|换至")
    private val smallTalk = Regex("""(?:我|我们|你|大家)?(?:今天|明天|刚刚|刚)?(?:上午|下午|晚上)?[零一二三四五六七八九十两\d:：]*[点时]?半?(?:下课|放学|吃饭|到家|睡觉|下班|上课)(?:了|啦|吗)?[。！!？?]*|(?:嗯+|好的?|收到|谢谢|哈哈+|晚安|早安)[。！!]*""")
    fun chat(text: String) = smallTalk.matches(text.trim())
    fun matches(text: String) = MessageTime.change.containsMatchIn(text) || additional.containsMatchIn(text)
    fun uncertainCancel(text: String) = Regex("可能|也许|是否|不确定|据说|[吗么嘛？?]|要不要|会不会|不取消|未取消|没有取消|别取消|取消延期|如果|假如|若是|万一|暂定|暂不|考虑|传闻|听说|不一定|待确认").containsMatchIn(text)
    fun reschedule(text: String) = MessageTime.change.containsMatchIn(text) || Regex("推迟|顺延|延期|改期").containsMatchIn(text)
    fun decision(item: ParsedProposalItem): RouteDecision = when (item.action) {
        ProposalAction.IGNORE -> RouteDecision.IGNORE
        ProposalAction.CREATE -> if (matches(item.evidenceQuote) || item.patch.title == "校园通知")
            RouteDecision.NEED_CLOUD else RouteDecision.LOCAL_CREATE
        ProposalAction.NEEDS_REVIEW -> if ((matches(item.evidenceQuote) || item.patch.title == "校园通知") &&
            !uncertainCancel(item.evidenceQuote))
            RouteDecision.NEED_CLOUD else RouteDecision.NEED_REVIEW
        else -> RouteDecision.LOCAL_UPDATE
    }
    // 不能把用户的假设、提问或否定句截成肯定的取消通知。
    fun question(text: String) = Regex("取消[^。；;！!\\n]*[？?]").containsMatchIn(text)
    fun topic(name: String) = CampusNotice.name(name).removePrefix("拍摄").removePrefix("拍")
        .replace("毕业合影", "毕业照").replace(Regex("[\\s，,。]+"), "")

    // 三个入口经过不同的分组和 OCR，只有去掉空白、标点、消息包裹后仍相同才视为同一份原文。
    private val separators = Regex("""[\s，,。！!；;：:、]+""")
    fun canonical(text: String) = CampusNotice.cleanEnvelope(text).replace(separators, "")

    private val newSession = Regex("再开一场|另[一有]场|新增场次|加开一场|第二场")
    fun separateSession(text: String) = newSession.containsMatchIn(text) && !matches(text)

    /** 没有可信来源时间的冲突不能和已确认的新版直接合并，包括云端解析出的 UPDATE。 */
    fun protectUnknownChange(item: ParsedProposalItem): ParsedProposalItem {
        val current = item.targetTask ?: return item
        if (item.sourceTimestampMillis != null || item.action != ProposalAction.UPDATE) return item
        val changesSchedule = item.patch.deadlineMillis?.let { it != current.deadlineMillis } == true ||
            item.patch.placeKeyword?.let { !ClassroomNumber.same(it, current.placeKeyword) } == true
        if (!changesSchedule) return item
        return item.copy(action = ProposalAction.NEEDS_REVIEW, pendingAction = ProposalAction.UPDATE,
            targetTask = null, candidates = listOf(current),
            changeSummary = "发送时间未知，时间或地点与已确认事项冲突。请选择原事项并核对差异")
    }

    fun reconcile(item: ParsedProposalItem, tasks: List<TaskEntity>): ParsedProposalItem {
        if (item.action != ProposalAction.CREATE && !item.canChooseDeadline) return item
        val patch = item.patch
        val quote = canonical(item.evidenceQuote)
        val targetId = item.targetTask?.id
        val sentAt = item.sourceTimestampMillis
        // 生成提议及确认写入共用此检查。取消记录只参与本机比对，不能作为 UPDATE 的目标。
        val topicName = patch.title?.let(::topic)
        val cancelled = tasks.asSequence().filter {
            it.isCompleted && it.cancelledAtMillis != null && topicName != null &&
                topic(it.title) == topicName &&
                (patch.deadlineMillis == null || it.deadlineMillis == null || patch.deadlineMillis == it.deadlineMillis)
        }.maxWithOrNull(compareBy<TaskEntity> { it.cancelledAtMillis }
            .thenBy { it.sourceTimestampMillis }.thenBy { it.id })
        if (cancelled != null) {
            val knownOld = sentAt != null && sentAt <= cancelled.sourceTimestampMillis
            return item.copy(action = if (knownOld) ProposalAction.STALE_SOURCE else ProposalAction.NEEDS_REVIEW,
                targetTask = null, patch = TaskPatch(), pendingAction = null, candidates = emptyList(),
                timeUncertain = false, changeSummary = "此场次已取消，不会重复新建。若确需恢复，请在已完成清单中操作")
        }
        val exactEvidence = tasks.filter { !it.isCompleted && quote.isNotBlank() &&
            (targetId == null || it.id == targetId) &&
            it.sourceQuote?.let(::canonical) == quote &&
            (patch.placeKeyword == null || ClassroomNumber.same(patch.placeKeyword, it.placeKeyword)) &&
            (patch.deadlineMillis == null || patch.deadlineMillis == it.deadlineMillis) }
        if (exactEvidence.size == 1 && !separateSession(item.evidenceQuote)) {
            val existing = exactEvidence.single()
            return TaskUpdateEngine.reviewProposal(item.copy(action = ProposalAction.DUPLICATE, targetTask = existing,
                patch = TaskPatch(), changeSummary = "相同原文的事项已存在，保留当前安排"), existing)
        }
        if (targetId != null) return item
        val reviewCreation = item.canChooseDeadline
        val name = topic(patch.title ?: return item)
        val sameTopic = tasks.filter { !it.isCompleted && topic(it.title) == name &&
            it.category != TaskCategory.BILL && it.category != TaskCategory.DELIVERY }
        if (separateSession(item.evidenceQuote) && sameTopic.none { it.deadlineMillis == patch.deadlineMillis }) return item
        // 优先匹配确切场次。改期且换地点后，旧截图可能与新安排没有一个相同字段。
        val candidates = sameTopic.filter {
            patch.deadlineMillis != null && it.deadlineMillis == patch.deadlineMillis
        }.ifEmpty {
            sameTopic.filter {
                it.sourceQuote == item.evidenceQuote || ClassroomNumber.same(it.placeKeyword, patch.placeKeyword) ||
                    it.sourceApp == item.sourceApp || it.sourceType != item.sourceType ||
                    it.version > 1 || sentAt == null || sentAt <= it.sourceTimestampMillis
            }
        }
        if (candidates.isEmpty()) return item
        val task = candidates.singleOrNull()
        val delta = patch.copy(title = null, category = null,
            deadlineMillis = patch.deadlineMillis?.takeUnless { it == task?.deadlineMillis },
            placeKeyword = patch.placeKeyword?.takeUnless { ClassroomNumber.same(it, task?.placeKeyword) },
            detailAppend = patch.detailAppend?.takeUnless { it.isBlank() || task != null && it in task.detail })
        if (task == null || reviewCreation || delta.deadlineMillis != null || delta.placeKeyword != null) {
            if (task != null && (item.sourceTimestampMillis ?: Long.MAX_VALUE) < task.sourceTimestampMillis)
                return TaskUpdateEngine.reviewProposal(item, task)
            return item.copy(action = ProposalAction.NEEDS_REVIEW, candidates = candidates, patch = delta,
                pendingAction = ProposalAction.UPDATE, changeSummary = "已有同名安排，时间或地点有冲突，请选择原事项核对")
        }
        val duplicate = delta == TaskPatch()
        return TaskUpdateEngine.reviewProposal(item.copy(targetTask = task, patch = delta,
            action = if (duplicate) ProposalAction.DUPLICATE else ProposalAction.UPDATE,
            changeSummary = if (duplicate) "该事项已存在" else "已有相同安排，请核对补充信息"), task)
    }
}
