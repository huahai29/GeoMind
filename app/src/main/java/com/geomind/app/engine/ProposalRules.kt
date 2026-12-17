package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

internal object PickupCodes {
    private const val VALUE = """(?:[A-Za-z0-9]{1,3}-[A-Za-z0-9]{1,3}-[A-Za-z0-9]{2,5}|[A-Za-z]\d{1,2}-\d{2,5}|\d{4,8})(?![A-Za-z0-9-])"""
    val prefixed = Regex("""((?:新?取件码|取货码|提货码|新码|验证码)[为是：:\s]*|凭\s*)($VALUE)""")
    private val bare = Regex(VALUE)
    private val structured = Regex("""(?<![A-Za-z0-9-])(?=[A-Za-z0-9]+-)$VALUE""")
    fun read(text: String): String? = prefixed.find(text)?.groupValues?.get(2) ?: bare.matchEntire(text.trim())?.value
    fun readNotice(text: String): String? = prefixed.findAll(text).lastOrNull()?.groupValues?.get(2)
        ?: structured.find(text)?.value ?: bare.matchEntire(text.trim())?.value
}

internal fun List<ParsedProposalItem>.distinctProposals(): List<ParsedProposalItem> {
    val pending = mutableListOf<ParsedProposalItem>()
    for (item in distinctBy { listOf(it.action, it.targetTask?.id, it.patch, it.evidenceQuote.trim(), it.timeUncertain) }) {
        val name = item.campusCreateName()
        if (name == null) {
            pending.add(item)
            continue
        }
        val sameTopic = pending.indices.filter { index ->
            val other = pending[index]
            other.campusCreateName() == name && other.noticeOrigin() == item.noticeOrigin() &&
                MessageTime.matchesOccurrence(MessageTime.beforeChange(item.evidenceQuote),
                    item.referenceTimestampMillis, other.patch.deadlineMillis) &&
                MessageTime.matchesOccurrence(MessageTime.beforeChange(other.evidenceQuote),
                    other.referenceTimestampMillis, item.patch.deadlineMillis)
        }
        val oldTime = MessageTime.beforeChange(item.evidenceQuote)?.let { MessageTime.parse(it, item.referenceTimestampMillis) }
        val candidates = sameTopic.filter { index ->
            val other = pending[index]
            item.patch.deadlineMillis != null && item.patch.deadlineMillis == other.patch.deadlineMillis ||
                oldTime != null && oldTime == other.patch.deadlineMillis
        }.ifEmpty {
            sameTopic.filter { index ->
                val other = pending[index]
                MessageTime.change.containsMatchIn(item.evidenceQuote) ||
                    item.sourceTimestampMillis != null && other.sourceTimestampMillis != null &&
                    item.sourceTimestampMillis < other.sourceTimestampMillis &&
                    MessageTime.change.containsMatchIn(other.evidenceQuote)
            }
        }
        when (candidates.size) {
            0 -> pending.add(item)
            1 -> {
                val index = candidates.single()
                pending[index] = mergeCampusCreates(pending[index], item)
            }
            else -> pending.add(item.copy(
                action = ProposalAction.NEEDS_REVIEW,
                patch = TaskPatch(),
                changeSummary = "有多条同名待确认事项，请核对原时间和对应场次"
            ))
        }
    }
    return pending
}

private fun ParsedProposalItem.campusCreateName(): String? {
    if (pendingAction == ProposalAction.UPDATE && candidates.isEmpty() && MessageTime.beforeChange(evidenceQuote) != null)
        return subject?.let(CampusNotice::specificName)
    return patch.title?.takeIf {
        targetTask == null && (action == ProposalAction.CREATE || canChooseDeadline) &&
            patch.category != TaskCategory.DELIVERY && patch.category != TaskCategory.BILL
    }?.let(CampusNotice::specificName)
}

private val groupCount = Regex("""\s*[（(]\s*\d+\s*条(?:新消息)?\s*[）)]\s*$""")

private fun ParsedProposalItem.noticeOrigin() = if (notificationPackage == null) {
    sourceApp.substringBefore(" (")
} else "$notificationPackage|${notificationTitle.replace(groupCount, "")}"

private fun mergeCampusCreates(first: ParsedProposalItem, second: ParsedProposalItem): ParsedProposalItem {
    val reversed = first.sourceTimestampMillis != null && second.sourceTimestampMillis != null &&
        first.sourceTimestampMillis > second.sourceTimestampMillis
    val older = if (reversed) second else first
    val latest = if (reversed) first else second
    val detail = listOfNotNull(older.patch.detailAppend, latest.patch.detailAppend)
        .filter { it.isNotBlank() && it != "请核对最新变动细节" }.distinct().joinToString("\n").ifBlank { null }
    val followsCreation = older.action == ProposalAction.CREATE && latest.pendingAction == ProposalAction.UPDATE
    return latest.copy(
        action = if (followsCreation && !latest.canChooseDeadline && latest.patch.deadlineMillis != null) ProposalAction.CREATE else latest.action,
        pendingAction = if (followsCreation) null else latest.pendingAction,
        patch = latest.patch.copy(
            title = latest.patch.title ?: older.patch.title,
            category = latest.patch.category ?: older.patch.category,
            detailAppend = detail,
            placeKeyword = latest.patch.placeKeyword ?: older.patch.placeKeyword,
            deadlineMillis = latest.patch.deadlineMillis ?: older.patch.deadlineMillis.takeUnless { latest.canChooseDeadline }
        ),
        evidenceQuote = listOf(older.evidenceQuote, latest.evidenceQuote).distinct().joinToString("；"),
        maskedPreview = listOf(older.maskedPreview, latest.maskedPreview).filter { it.isNotBlank() }.distinct().joinToString("；"),
        changeSummary = if (latest.canChooseDeadline) latest.changeSummary else "已合并同一事项的待确认通知"
    )
}

internal fun TaskEntity.matchesImport(item: ParsedProposalItem): Boolean {
    val patch = item.patch
    if (isCompleted || category != patch.category) return false
    if (category == TaskCategory.DELIVERY) {
        val code = PickupCodes.read(patch.detailAppend.orEmpty())
        if (code != null) return code == PickupCodes.read(detail) && placeKeyword == patch.placeKeyword
    }
    if (deadlineMillis != patch.deadlineMillis || !ClassroomNumber.same(placeKeyword, patch.placeKeyword)) return false
    return sourceQuote == item.evidenceQuote ||
        (deadlineMillis != null && title == patch.title && detail == patch.detailAppend.orEmpty())
}

internal fun deadlineGroup(deadline: Long?, now: Long): String? = when {
    deadline == null -> null
    deadline < now -> "OVERDUE"
    deadline <= now + 86_400_000L -> "URGENT"
    deadline <= now + 7 * 86_400_000L -> "WEEK"
    else -> "FUTURE"
}
