package com.geomind.app.viewmodel

import com.geomind.app.engine.ParsedProposalItem

/** 每次只替换或消费正在显示的提议，保留同一分享中的其余事项和新到消息。 */
internal fun List<ParsedProposalItem>.advanceReview(
    current: ParsedProposalItem, replacement: ParsedProposalItem? = null
): List<ParsedProposalItem> {
    if (firstOrNull()?.operationId != current.operationId) return this
    return listOfNotNull(replacement?.copy(operationId = current.operationId,
        importSessionId = current.importSessionId, sourceType = current.sourceType)) + drop(1)
}

internal fun List<ParsedProposalItem>.appendIncoming(incoming: List<ParsedProposalItem>) =
    this + incoming.filterNot { item ->
        any { it.operationId == item.operationId || (it.evidenceQuote == item.evidenceQuote &&
            it.sourceType == item.sourceType && it.sourceTimestampMillis == item.sourceTimestampMillis &&
            it.patch == item.patch && it.action == item.action && it.targetTask?.id == item.targetTask?.id) }
    }
