package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

internal object PickupCodes {
    private const val VALUE = """(?:[A-Za-z0-9]{1,3}-[A-Za-z0-9]{1,3}-[A-Za-z0-9]{2,5}|[A-Za-z]\d{1,2}-\d{2,5}|\d{4,8})(?![A-Za-z0-9-])"""
    val prefixed = Regex("""((?:新?取件码|取货码|提货码|新码|验证码)[为是：:\s]*|凭\s*)($VALUE)""")
    private val bare = Regex(VALUE)
    fun read(text: String): String? = prefixed.find(text)?.groupValues?.get(2) ?: bare.matchEntire(text.trim())?.value
}

internal fun List<ParsedProposalItem>.distinctProposals() = distinctBy {
    listOf(it.action, it.targetTask?.id, it.patch, it.evidenceQuote.trim(), it.timeUncertain)
}

internal fun TaskEntity.matchesImport(item: ParsedProposalItem): Boolean {
    val patch = item.patch
    if (isCompleted || category != patch.category) return false
    if (category == TaskCategory.DELIVERY) {
        val code = PickupCodes.read(patch.detailAppend.orEmpty())
        if (code != null) return code == PickupCodes.read(detail) && placeKeyword == patch.placeKeyword
    }
    if (deadlineMillis != patch.deadlineMillis || placeKeyword != patch.placeKeyword) return false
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
