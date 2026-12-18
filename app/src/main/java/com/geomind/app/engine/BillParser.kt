package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory

internal fun parseBillClause(
    clause: String,
    sourceApp: String,
    messageTimestampMillis: Long?,
    maskedPreview: String,
    referenceTimestampMillis: Long?
): ParsedProposalItem? {
    val utility = UtilityPayment.read(clause)
    if (utility != null) {
        val deadline = MessageTime.parse(clause, referenceTimestampMillis).takeUnless { MessageTime.ambiguousClock(clause) }
        val timeReview = deadline == null && MessageTime.hinted(clause)
        return ParsedProposalItem(
            action = if (timeReview) ProposalAction.NEEDS_REVIEW else ProposalAction.CREATE,
            patch = TaskPatch(title = utility.title, detailAppend = utility.detail, category = TaskCategory.BILL,
                deadlineMillis = deadline),
            timeUncertain = timeReview,
            changeSummary = MessageTime.incompleteReview(clause, referenceTimestampMillis).takeIf { timeReview },
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }
    if (!SUBSCRIPTION_HINT.containsMatchIn(clause) &&
        ("账单提醒" !in clause || UtilityPayment.hasSubject(clause))) return null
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

/** Only handles explicit utility payment requests; balances and completed payments are not requests. */
internal data class UtilityPayment(val title: String, val detail: String?) {
    companion object {
        private val subject = Regex("""(?:宿舍)?(?:空调电费|电费|水费|网费)""")
        private val blocked = Regex("""已(?:成功)?[缴交]费|[缴交]费(?:已)?成功|充值[已到]|已充值|已结清|已支付|无需|不用|[？?]|\bOTP\b""")
        private val actions = Regex("""(?:请(?:于|在)?|必须|务必|需(?:要)?|记得|待完成)[^，,。；;\n]{0,36}?(充值|完成缴费|缴纳|缴费|续费)""")
        private const val AMOUNT = """(\d{1,6}(?:\.\d{1,2})?)\s*元"""
        private val rechargeAmount = Regex("""充值\s*$AMOUNT""")
        private val billedAmount = Regex("""(?:共计|应缴(?:金额)?|需缴(?:纳)?|本期金额)[：:\s]*$AMOUNT""")
        private val balance = Regex("""(?:余额|还剩)(?:已)?不足\s*[零〇一二两三四五六七八九十\d.]+\s*元""")
        private val consequence = Regex("""以免[^。；;!\n]+""")

        fun hasSubject(text: String) = subject.containsMatchIn(text)

        fun read(text: String): UtilityPayment? {
            if (blocked.containsMatchIn(text) || SUBSCRIPTION_HINT.containsMatchIn(text)) return null
            val type = subject.find(text)?.value ?: return null
            val action = actions.find(text)?.groupValues?.get(1) ?: return null
            val recharge = action == "充值"
            val amount = (if (recharge) rechargeAmount else billedAmount).find(text)?.groupValues?.get(1)
            val info = listOfNotNull(
                amount?.let { (if (recharge) "充值金额：" else "应缴金额：") + it + "元" },
                balance.find(text)?.value,
                consequence.find(text)?.value
            ).joinToString(" · ").ifBlank { null }
            return UtilityPayment(if (recharge) type + "充值" else if (action == "续费") type + "续费" else "缴纳" + type, info)
        }
    }
}
