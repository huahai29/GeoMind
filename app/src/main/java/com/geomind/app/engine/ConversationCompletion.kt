package com.geomind.app.engine

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

/** 缺坐标的已知地点由地图选点处理。线上事项不要求填写线下地点。 */
internal fun TaskEntity.missingScheduleFields(): Set<PatchField> = buildSet {
    if (!isScheduleCandidate()) return@buildSet
    if (deadlineMillis == null) add(PatchField.DEADLINE)
    val remote = online.containsMatchIn(title + " " + detail)
    val deadlineOnly = category == TaskCategory.STUDY && !onSite.containsMatchIn(title)
    if (placeId == null && placeKeyword.isNullOrBlank() && !remote && !deadlineOnly) {
        add(PatchField.PLACE)
    }
}

private fun TaskEntity.isScheduleCandidate() =
    !isCompleted && cancelledAtMillis == null && category != TaskCategory.BILL && category != TaskCategory.DELIVERY

private val onSite = Regex("答辩|考试|线下|现场|面试|集合")
private val online = Regex("线上|在线提交|网课|腾讯会议|无需到场")

/** 只保存已确认通知的来源和版本。调用方在通知授权锁内访问，撤权即清空。 */
internal class ConversationCompletion {
    companion object {
        const val LAYER = "L1_COMPLETION"
        private const val WINDOW = 30 * 60_000L
        private const val MAX_ANCHORS = 200

        fun fragment(text: String, source: String, sentAt: Long?): ParsedProposalItem? {
            val body = CampusNotice.cleanEnvelope(text)
            val patch = CompletionFragment.parse(body, sentAt) ?: return null
            val masked = PrivacyMasker.MaskSession().maskText(body)
            return ParsedProposalItem(
                action = ProposalAction.NEEDS_REVIEW,
                pendingAction = ProposalAction.UPDATE,
                patch = patch,
                sourceApp = source,
                sourceType = SourceType.NOTIFICATION,
                sourceTimestampMillis = sentAt,
                evidenceQuote = masked,
                maskedPreview = masked,
                routeLayer = LAYER
            )
        }
    }

    private data class Conversation(val pkg: String, val key: String)
    private data class Anchor(val conversation: Conversation, val version: Int, val sentAt: Long)
    private val anchors = linkedMapOf<Long, Anchor>()

    private fun ParsedProposalItem.conversation(): Conversation? {
        if (sourceType != SourceType.NOTIFICATION) return null
        val pkg = notificationPackage?.takeIf { it.isNotBlank() } ?: return null
        val key = notificationConversationKey?.takeIf { it.isNotBlank() } ?: return null
        return Conversation(pkg, key)
    }

    fun clear() = anchors.clear()

    private fun prune(now: Long) {
        anchors.entries.removeAll { now - it.value.sentAt !in 0..WINDOW }
    }

    fun remember(proposal: ParsedProposalItem, task: TaskEntity, now: Long) {
        prune(now)
        anchors.remove(task.id)
        if (proposal.action != ProposalAction.CREATE && proposal.action != ProposalAction.UPDATE &&
            !(proposal.action == ProposalAction.CANCEL && task.isCompleted && task.cancelledAtMillis != null)) return
        val conversation = proposal.conversation() ?: return
        val sentAt = proposal.sourceTimestampMillis ?: return
        if (sentAt <= 0L || now - sentAt !in 0..WINDOW || task.sourceTimestampMillis != sentAt) return
        anchors[task.id] = Anchor(conversation, task.version, sentAt)
        if (anchors.size > MAX_ANCHORS) anchors.remove(anchors.keys.first())
    }

    private fun findRestoration(fragment: ParsedProposalItem, tasks: List<TaskEntity>, now: Long): ParsedProposalItem {
        val conversation = fragment.conversation() ?: return fragment
        val sent = fragment.sourceTimestampMillis ?: return fragment
        if (now - sent !in 0..WINDOW) return fragment
        val matches = tasks.filter { task ->
            if (!CancelledSessionRestore.eligible(task, now)) return@filter false
            val anchor = anchors[task.id] ?: return@filter false
            anchor.conversation == conversation && anchor.version == task.version &&
                anchor.sentAt == task.sourceTimestampMillis && sent > anchor.sentAt &&
                CancelledSessionRestore.topicMatches(fragment.evidenceQuote, task.title)
        }
        val target = matches.singleOrNull() ?: return fragment.copy(candidates = matches)
        return fragment.copy(targetTask = target, changeSummary = "恢复同会话中已取消的原事项，保留原时间和地点。")
    }

    fun resolve(fragment: ParsedProposalItem, tasks: List<TaskEntity>, now: Long): ParsedProposalItem {
        prune(now)
        if (fragment.isRestorationNotice) return findRestoration(fragment, tasks, now)
        if (fragment.routeLayer != LAYER || fragment.action != ProposalAction.NEEDS_REVIEW ||
            fragment.pendingAction != ProposalAction.UPDATE || fragment.targetTask != null) return fragment
        val conversation = fragment.conversation() ?: return fragment
        val sentAt = fragment.sourceTimestampMillis ?: return fragment
        if (sentAt <= 0L || now - sentAt !in 0..WINDOW) return fragment
        val candidates = tasks.filter { task ->
            val anchor = anchors[task.id] ?: return@filter false
            anchor.conversation == conversation && anchor.version == task.version &&
                task.sourceTimestampMillis == anchor.sentAt && sentAt > anchor.sentAt &&
                task.isScheduleCandidate()
        }
        val target = candidates.singleOrNull() ?: return fragment.copy(
            candidates = candidates,
            changeSummary = if (candidates.isEmpty()) "没有可靠的同会话候选，请核对原文"
                else "同一会话近期有多项安排，请选择要补充的事项"
        )
        val missing = target.missingScheduleFields()
        val patch = fragment.patch.copy(
            placeKeyword = fragment.patch.placeKeyword?.takeUnless { ClassroomNumber.same(it, target.placeKeyword) }
        )
        if (patch == TaskPatch()) {
            return fragment.copy(action = ProposalAction.DUPLICATE, pendingAction = null, changeSummary = "已记录该地点")
        }
        val conflictsWithPlace = patch.placeKeyword != null && PatchField.PLACE !in missing
        val conflictsWithTime = patch.deadlineMillis != null && PatchField.DEADLINE !in missing
        if (conflictsWithPlace || conflictsWithTime) {
            return fragment.copy(candidates = candidates, changeSummary = "请先选择事项，核对时间或地点是否适用")
        }
        if (patch.detailAppend != null && patch.detailAppend in target.detail &&
            patch.placeKeyword == null && patch.deadlineMillis == null) {
            return fragment.copy(action = ProposalAction.DUPLICATE, pendingAction = null, changeSummary = "已记录这条要求")
        }
        return fragment.copy(
            action = ProposalAction.UPDATE, pendingAction = null, targetTask = target, patch = patch,
            candidates = emptyList(), changeSummary = "同一会话的补充信息，请核对后确认"
        )
    }
}
