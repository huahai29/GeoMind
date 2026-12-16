package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory

internal fun parseBillClause(
    clause: String,
    sourceApp: String,
    messageTimestampMillis: Long?,
    maskedPreview: String,
    referenceTimestampMillis: Long?
): ParsedProposalItem {
    val amount = Regex("""(\d+(?:\.\d{1,2})?\s*元)""").find(clause)?.value
    val explicitDeadline = MessageTime.parse(clause, referenceTimestampMillis)
    val chargeDate = if (MessageTime.hinted(clause)) MessageTime.date(clause, referenceTimestampMillis) else null
    return ParsedProposalItem(
        action = ProposalAction.CREATE,
        patch = TaskPatch(
            title = "会员自动续费防反薅预警",
            detailAppend = listOfNotNull(
                chargeDate?.let { "扣费日期：$it" },
                amount?.let { "预计扣费：$it" },
                "请核对是否需要提前关闭自动续费"
            ).joinToString(" · "),
            category = TaskCategory.BILL,
            deadlineMillis = explicitDeadline
        ),
        timeUncertain = explicitDeadline == null,
        evidenceQuote = clause,
        sourceApp = sourceApp,
        sourceTimestampMillis = messageTimestampMillis,
        maskedPreview = maskedPreview
    )
}
