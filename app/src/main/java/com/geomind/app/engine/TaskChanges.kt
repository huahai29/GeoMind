package com.geomind.app.engine

import com.geomind.app.data.entity.TaskEntity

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
    fun uncertainCancel(text: String) = Regex("可能|也许|是否|不确定|据说|[吗么嘛？?]|要不要|会不会|不取消|未取消|没有取消|别取消|取消延期").containsMatchIn(text)
    fun reschedule(text: String) = MessageTime.change.containsMatchIn(text) || Regex("推迟|顺延|延期|改期").containsMatchIn(text)
    fun decision(item: ParsedProposalItem): RouteDecision = when (item.action) {
        ProposalAction.IGNORE -> RouteDecision.IGNORE
        ProposalAction.CREATE -> if (matches(item.evidenceQuote) || item.patch.title == "校园通知")
            RouteDecision.NEED_CLOUD else RouteDecision.LOCAL_CREATE
        ProposalAction.NEEDS_REVIEW -> if (matches(item.evidenceQuote) && !uncertainCancel(item.evidenceQuote))
            RouteDecision.NEED_CLOUD else RouteDecision.NEED_REVIEW
        else -> RouteDecision.LOCAL_UPDATE
    }
    // 不能把用户的假设、提问或否定句截成肯定的取消通知。
    fun question(text: String) = Regex("取消[^。；;！!\\n]*[？?]").containsMatchIn(text)
    fun topic(name: String) = CampusNotice.name(name).removePrefix("拍摄").removePrefix("拍")
        .replace("毕业合影", "毕业照").replace(Regex("[\\s，,。]+"), "")

    fun reconcile(item: ParsedProposalItem, tasks: List<TaskEntity>): ParsedProposalItem {
        if ((item.action != ProposalAction.CREATE && !item.canChooseDeadline) || item.patch.title == null) return item
        val patch = item.patch
        val name = topic(item.patch.title)
        val cancelled = tasks.filter {
            it.isCompleted && it.cancelledAtMillis != null && topic(it.title) == name &&
                (patch.deadlineMillis == null || it.deadlineMillis == null || patch.deadlineMillis == it.deadlineMillis)
        }.maxByOrNull { it.cancelledAtMillis!! }
        if (cancelled != null) {
            val older = item.sourceTimestampMillis?.let { it <= cancelled.sourceTimestampMillis } == true
            return item.copy(action = if (older) ProposalAction.STALE_SOURCE else ProposalAction.NEEDS_REVIEW,
                targetTask = null, patch = TaskPatch(), pendingAction = null, candidates = emptyList(),
                timeUncertain = false, changeSummary = "此场次已取消。若要恢复，请在已完成清单中操作")
        }
        if (item.action != ProposalAction.CREATE) return item
        val sameTopic = tasks.filter { !it.isCompleted && topic(it.title) == name }
        // 优先匹配确切场次。改期且换地点后，旧截图可能与新安排没有一个相同字段。
        val candidates = sameTopic.filter {
            patch.deadlineMillis != null && it.deadlineMillis == patch.deadlineMillis
        }.ifEmpty {
            sameTopic.filter {
                it.sourceQuote == item.evidenceQuote || it.placeKeyword == patch.placeKeyword ||
                    it.version > 1 || item.sourceTimestampMillis == null ||
                    item.sourceTimestampMillis <= it.sourceTimestampMillis
            }
        }
        if (candidates.isEmpty()) return item
        val task = candidates.singleOrNull()
        val delta = patch.copy(title = null, category = null,
            deadlineMillis = patch.deadlineMillis?.takeUnless { it == task?.deadlineMillis },
            placeKeyword = patch.placeKeyword?.takeUnless { it == task?.placeKeyword },
            detailAppend = patch.detailAppend?.takeUnless { it.isBlank() || task != null && it in task.detail })
        if (task == null || delta.deadlineMillis != null || delta.placeKeyword != null) {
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
