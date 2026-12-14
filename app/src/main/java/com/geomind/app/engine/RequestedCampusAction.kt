package com.geomind.app.engine

internal data class RequestedCampusAction(
    val title: String,
    val timeText: String,
    val venueText: String?,
    val prefixHasDate: Boolean
) {
    companion object {
        private val separator = Regex("""[，,]+""")
        private val instruction = Regex("""^(?:请(?:各位同学|同学们|各位|大家)?|务必|须)\s*(?:于|在)?\s*""")
        private val action = Regex("""领取|领用|借用|归还|交回|签到|报到|集合""")
        private val travel = Regex("""到达|前往|到|在|去""")
        private val objectEnd = Regex("""并(?:于|在|请|前往)|随后|之后|即可|以便|用于""")

        fun findAll(clause: String): List<RequestedCampusAction> {
            // 改期和取消继续使用原有的事项匹配及版本判断。
            if (MessageTime.change.containsMatchIn(clause) || "取消" in clause || "停课" in clause) {
                return emptyList()
            }
            var prefixHasDate = false
            return clause.split(separator).mapNotNull { raw ->
                val request = parse(raw.trim(), prefixHasDate)
                prefixHasDate = prefixHasDate || MessageTime.hasDateHint(raw)
                request
            }
        }

        private fun parse(text: String, prefixHasDate: Boolean): RequestedCampusAction? {
            val request = instruction.find(text) ?: return null
            val body = text.substring(request.range.last + 1)
            val verb = action.find(body) ?: return null
            val beforeAction = body.substring(0, verb.range.first).trim()
            if (!MessageTime.hasClock(beforeAction)) return null
            val tail = body.substring(verb.range.last + 1)
            val objectText = tail.split(objectEnd, limit = 2).first().trim()
            if (objectText.isEmpty() && verb.value !in setOf("签到", "报到", "集合")) return null
            if (objectText.length > 24) return null
            val direction = travel.findAll(beforeAction).lastOrNull()
            val venue = direction?.let { beforeAction.substring(it.range.last + 1).trim() }
                ?.takeIf { it.isNotEmpty() && !MessageTime.hasClock(it) }
            val clock = if (venue == null) beforeAction
                else beforeAction.substring(0, direction.range.first).trim()
            if (!MessageTime.hasClock(clock)) return null
            val timeText = if (MessageTime.hasClock(tail)) "$clock，$tail" else clock
            return RequestedCampusAction(verb.value + objectText, timeText, venue, prefixHasDate)
        }
    }
}
