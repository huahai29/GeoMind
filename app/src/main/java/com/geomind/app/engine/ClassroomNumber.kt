package com.geomind.app.engine

/** 只在地点解析阶段转换房号。楼名、消息原文和其他业务编号保留原样。 */
internal object ClassroomNumber {
    private const val DIGITS = "零一二三四五六七八九"
    private const val NUMBER = "[0-9０-９零〇一二三四五六七八九两十百千]{2,8}"
    private const val ROOM = """[\s　]*(?:([A-Za-zＡ-Ｚａ-ｚ])[\s　]*(?:[-－][\s　]*)?)?($NUMBER)(?:[\s　]*(?:教室|室))?"""
    private const val BUILDING = "(?:楼|馆|中心|礼堂|厅|教室|[一二三四五六七八九十]教)"
    private val label = Regex("""^((?:.*$BUILDING)?)$ROOM$""")
    private val embedded = Regex("""($BUILDING)$ROOM(?![0-9０-９A-Za-z零〇一二三四五六七八九十百千万年月日点时分号层])""")
    private val hundreds = Regex("""([一二两三四五六七八九])百(?:零([一二三四五六七八九])|([一二三四五六七八九])十([一二三四五六七八九])?)?""")

    private fun digits(raw: String): String? {
        val value = raw.replace('〇', '零')
        if ('百' in value) {
            val parts = hundreds.matchEntire(value)?.groupValues ?: return null
            val units = parts[2].ifEmpty { parts[4] }
            return digits(parts[1].replace('两', '二') + parts[3].ifEmpty { "零" } + units.ifEmpty { "零" })
        }
        if (value.length !in 2..6) return null
        return buildString {
            for (c in value) append(when (c) {
                in '0'..'9' -> c
                in '０'..'９' -> '0' + (c - '０')
                in DIGITS -> '0' + DIGITS.indexOf(c)
                else -> return null
            })
        }
    }

    private fun format(match: MatchResult, compact: Boolean): String {
        val (building, letter, number) = match.destructured
        val digits = digits(number) ?: return match.value
        val prefix = letter.firstOrNull()?.let { c ->
            when (c) {
                in 'Ａ'..'Ｚ' -> 'A' + (c - 'Ａ')
                in 'ａ'..'ｚ' -> 'A' + (c - 'ａ')
                else -> c.uppercaseChar()
            }
        }?.toString().orEmpty()
        val gap = if (!compact && building.isNotEmpty() &&
            match.value.getOrNull(building.length)?.isWhitespace() == true) " " else ""
        return building + gap + prefix + digits
    }

    fun display(value: String): String = label.replace(value.trim()) { format(it, compact = false) }

    fun inSentence(text: String): String = embedded.replace(text) { format(it, compact = false) }

    fun key(value: String): String = label.replace(value.trim()) { format(it, compact = true) }

    fun hasRoom(value: String): Boolean {
        val match = label.matchEntire(value.trim()) ?: return false
        return digits(match.groupValues[3]) != null
    }

    fun same(a: String?, b: String?): Boolean =
        a == b || (a != null && b != null && key(a).equals(key(b), ignoreCase = true))
}
