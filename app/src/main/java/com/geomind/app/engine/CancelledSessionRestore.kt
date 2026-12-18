package com.geomind.app.engine

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity

/** Local, conservative recognition. A restore notice is never a new-item draft. */
internal object CancelledSessionRestore {
    const val LAYER = "L1_RESTORE_REVIEW"
    const val MANUAL = "没有可靠的原场次关联。请到已完成清单核对并手动恢复原事项。"
    private val signal = Regex("恢复正常举行|恢复举行|照常举行|取消决定撤销|撤销取消决定")
    private val uncertain = Regex("尚未|还没|未确认|不再|是否|可能|拟|计划|如果|假如|若|另行通知|[？?]|确认中|讨论")
    private val changed = Regex("新一届|新一场|另加|另有|加开|改期|改为|改到|换到|调整|延期|推迟|提前至|地点为|时间为")
    private val unchanged = Regex("(?:原定)?(?:时间[和、，,及]?地点|时间与地点|时间|地点)(?:均|都)?不变")
    private val contextOnly = Regex("^(?:由于|因|因为|天气|根据|经|接到|刚刚?收到|通知|最新通知)")
    private val separateAction = Regex("提交|上传|取件|领取|缴费|充值|参加|集合|打印|选课|签到|还书")
    private val explicitSchedule = Regex("[0-9一二三四五六七八九十两]+[点时月日]|今天|明天|后天|下周|本周")

    fun notice(text: String, source: String, sent: Long?): ParsedProposalItem? {
        val body = CampusNotice.cleanEnvelope(text.trim())
        val meaning = body.trimEnd('。', '！', '!', '；', ';', ' ', '\n')
        val anchor = signal.find(meaning) ?: return null
        // Do not steal a whole multi-item message from the normal parser.
        if (uncertain.containsMatchIn(body) || meaning.any { it in "。；;！!\n" }) return null
        val leading = meaning.take(anchor.range.first)
        val prelude = leading.split('，', ',').dropLast(1)
        if (separateAction.containsMatchIn(leading) ||
            prelude.any { it.isNotBlank() && !contextOnly.containsMatchIn(it.trim()) }) return null
        val tail = meaning.substring(anchor.range.last + 1).trim(' ', '，', ',')
        if (tail.isNotEmpty() && !unchanged.matches(tail)) return null
        val masked = PrivacyMasker.MaskSession().maskText(body)
        return ParsedProposalItem(ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), evidenceQuote = body,
            sourceApp = source, sourceTimestampMillis = sent, routeLayer = LAYER,
            maskedPreview = masked, changeSummary = MANUAL)
    }

    fun topicMatches(quote: String, title: String): Boolean {
        if (uncertain.containsMatchIn(quote) || changed.containsMatchIn(quote) || explicitSchedule.containsMatchIn(quote)) return false
        val hit = signal.find(quote) ?: return false
        val subject = quote.take(hit.range.first).split(Regex("[，,。；;！!：:\\n]")).lastOrNull()
            ?.trim()?.removePrefix("原定的")?.removePrefix("原定")?.trim().orEmpty()
        return subject.length in 2..40 && subject != "活动" && subject != "安排" &&
            (ChangeIntent.topic(title).contains(subject) || title.contains(subject))
    }

    fun eligible(task: TaskEntity, now: Long) =
        task.isCompleted && task.cancelledAtMillis != null && (task.deadlineMillis ?: 0L) > now

    fun apply(proposal: ParsedProposalItem, old: TaskEntity, now: Long, reminder: Long? = null): TaskUpdateResult? {
        val target = proposal.targetTask ?: return null
        val sent = proposal.sourceTimestampMillis ?: return null
        if (!proposal.isVerifiedRestoration || !eligible(old, now) ||
            old.id != target.id || old.version != target.version || sent <= old.sourceTimestampMillis ||
            sent > now || (reminder != null && (reminder <= now || reminder > requireNotNull(old.deadlineMillis)))) return null
        val reopened = TaskUpdateEngine.toggleCompletion(
            old.copy(remindAtMillis = reminder, snoozedFromMillis = null, reminderResolution = null), now
        )
        return reopened.copy(
            updatedTask = reopened.updatedTask.copy(sourceTimestampMillis = sent),
            changeSummary = if (reminder == null) "恢复原事项（未自动设置提醒）" else "恢复原事项并设置提醒"
        )
    }
}

internal val ParsedProposalItem.isRestorationNotice: Boolean
    get() = action == ProposalAction.NEEDS_REVIEW && routeLayer == CancelledSessionRestore.LAYER

internal val ParsedProposalItem.isVerifiedRestoration: Boolean
    get() = isRestorationNotice && targetTask != null && sourceType == SourceType.NOTIFICATION &&
        !notificationPackage.isNullOrBlank() && !notificationConversationKey.isNullOrBlank() &&
        patch == TaskPatch() && sourceTimestampMillis != null
