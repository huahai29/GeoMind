package com.geomind.app.engine

/**
 * 只识别足以确定为独立安排的窄句式。普通校园规则仍由 CampusNotice/CampusEventParser 处理。
 * 附带要求不成为独立日程；这里提取的日期只用于同一组安排的时间换算。
 */
internal object CampusAgenda {
    private val intro = Regex("""^(?:各位(?:同学|老师)|同学们|大家|另外|此外|还有|顺便通知)[\s，,：:]+""")
    private val course = Regex("""(?:[\d室]上|开始上)([\p{IsHan}A-Za-z0-9]{2,24}课)(?=[，,。；;！!？?\s]|$)""")
    private val namedEvent = Regex("""(?:进行|参加|举行|召开|开)([\p{IsHan}A-Za-z0-9]{0,20}?(?:体质健康测试|体能测试|补课|考试|讨论会|小组会议|组会|班级会议|补考|讲座|开幕式|大会|班会|答辩|体测))(?!成绩|结果|结束)""")
    private val returns = Regex("""(?:去|到|前往)图书馆(?:[一二三四五六七八九十\d]+[楼层])?(还书|归还(?:《[^》\r\n]+》)?)""")
    private val timedAction = Regex("""(?:去|前往|在|参加|举行|进行|召开|开班会|开会|开组会|提交|上传|归还|还书|缴费|充值)""")
    private val topic = Regex("""体测|体质健康测试|体能测试|考试|讨论会|组会|小组会议|讲座|补考|班会|答辩|补课|(?:提交|上传|上交)|还书|归还""")
    private val negative = Regex("""不用|无需|不要|不必|不需要|不用再|[没未]有必要|不参加|不去|不提交|未安排""")
    private val conditional = Regex("""(?:^|[，,])\s*(?:如果|假如|万一|若是|听说|据说|其他班|隔壁班|别的班)""")
    private val doubtful = Regex("""(?:已|已经|刚)(?:结束|完成|提交|上传|归还|还了)|(?:是否|要不要|会不会|是不是)|(?:成绩|结果)已|[吗么？?]$""")
    private val tail = Regex("""[，,]\s*(?=(?:请(?:大家)?|记得|务必|答辩前|[穿带]|文件命名|文件名|逾期|以免))""")
    private val advance = Regex("""提前\s*([零〇一二两三四五六七八九十\d]{1,3})\s*分钟(?:到达|到场|入场|签到)""")
    private val footwear = Regex("""(?:记得|请)?(穿[^，,。；;\n]{1,12}?)(?:参加|入场|$)""")
    private val prerequisite = Regex("""答辩前(?:需要|须|请|记得)?([^，,。；;\n]+)""")
    private const val PERIOD = """(?:凌晨|上午|早上|中午|下午|晚上)"""
    private val newStart = Regex("""(?:(?:大后天|后天|明天|明早|明晚|今天|今晚|今早|(?:下下|下|本|这)?(?:周|星期|礼拜)[一二三四五六日天]|(?:\d{4}年)?\d{1,2}月\d{1,2}日|本月\d{1,2}[日号])\s*$PERIOD?|$PERIOD)(?=\s*[零〇一二两三四五六七八九十\d])""")
    private val alternateEnd = Regex("""(?:[至到或\-–—~～和]|原定|从|提前到|改到|换到|推迟到|延期至)\s*$""")

    fun primary(clause: String): String = clause.split(tail, limit = 2).first()
    fun startText(clause: String): String = intro.replaceFirst(clause.trimStart(), "")

    fun notActionable(clause: String, question: Boolean = false): Boolean {
        val main = primary(startText(clause))
        if (!topic.containsMatchIn(main) || ChangeIntent.matches(main)) return false
        return question || doubtful.containsMatchIn(main.trimEnd()) ||
            negative.containsMatchIn(main) || conditional.containsMatchIn(main)
    }

    fun title(clause: String): String? {
        if (notActionable(clause)) return null
        return titleShape(primary(startText(clause)))
    }

    private fun titleShape(main: String): String? {
        if (!MessageTime.hasClock(main)) return null
        return course.find(main)?.groupValues?.get(1)
            ?: namedEvent.find(main)?.groupValues?.get(1)
            ?: returns.find(main)?.groupValues?.get(1)
            ?: "领取体检报告".takeIf { "领取体检报告" in main }
    }

    fun verifiedAction(text: String): Boolean = !notActionable(text) && shapedAction(text)

    private fun shapedAction(text: String): Boolean {
        val main = primary(startText(text))
        return MessageTime.hasClock(main) && timedAction.containsMatchIn(main) &&
            (titleShape(main) != null || CampusAssignment.from(text) != null)
    }

    private fun independent(text: String): Boolean {
        val s = text.trimEnd(' ', '，', ',')
        return shapedAction(s) || (MessageTime.hasClock(s) && AgendaBoundary.action(s) &&
            !isRequirement(s) && !notActionable(s))
    }

    private fun isRequirement(s: String) = advance.containsMatchIn(s) || CampusNotice.isSupplement(s)

    fun weakBoundaries(text: String): List<Int> {
        if (ChangeIntent.matches(text) || "请于" in text && RequestedCampusAction.findAll(text).isNotEmpty()) return emptyList()
        val parallel = AgendaBoundary.cuts(text) + ClauseScope.cuts(text)
        val starts = newStart.findAll(text).filterNot { start ->
            // “明天下午…”是一个锚点，不在“下午”前二次切开。
            val before = text.take(start.range.first)
            alternateEnd.containsMatchIn(before)
        }.map { it.range.first }.toList()
        var left = 0
        return buildList {
            for ((i, index) in starts.withIndex()) {
                if (index <= left) continue
                val head = text.substring(left, index)
                val next = text.substring(index, starts.getOrElse(i + 1) { text.length })
                if (independent(head) && independent(next) && !(notActionable(head) && conditional.containsMatchIn(head))) {
                    add(index)
                    left = index
                }
            }
        }.plus(parallel).distinct().sorted()
    }

    fun details(clause: String, start: Long?): List<String> = buildList {
        advance.find(clause)?.let { match ->
            val minutes = MessageTime.number(match.groupValues[1])?.takeIf { it in 1..180 }
            val clock = if (minutes == null) null else start?.let {
                java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).minusMinutes(minutes.toLong()).toLocalTime()
            }
            add("到场要求：".plus(match.value).plus(if (clock != null) "（$clock）" else ""))
        }
        footwear.find(clause.trimEnd('。', '！', '!', '；', ';', ' '))?.let { add("着装：" + it.groupValues[1]) }
        prerequisite.find(clause)?.let { add("前置准备：" + it.groupValues[1]) }
    }
}
