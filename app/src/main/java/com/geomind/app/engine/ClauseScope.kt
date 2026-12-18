package com.geomind.app.engine

/** Boundaries preserve source offsets. A contrast can end a negative or historical scope. */
internal object ClauseScope {
    private val transition = Regex("""[,，]\s*(?:但是|不过|然而|但|可是|另外|而|你记得|今天|明天|后天)""")
    private val blocked = Regex("""不用|无需|不必|不去|隔壁|纸质版|已交|已经|交过|昨天|上周|负责""")
    private val positive = Regex("""我们班|你(?:记得|负责)|[，,]你|正常进行|还得|还是要|需要|请|务必""")
    private val past = Regex("""^(?:昨天|前天|上周|上次).*(?:开完了|已[经交]|交过了|发过去了|结束了)""")
    private val chat = Regex("""会不会下雨|是不是要下雨|上次.*(?:下雨|大雨).*回宿舍""")
    private val others = Regex("""^(?:小[一-龥]|他|她|隔壁班|其他班)[^，,。；;]{0,12}负责""")
    private val coordinator = Regex("""^(?:但是|不过|然而|但|可是)(?=.{2,})""")

    private val condition = Regex("""^(?:假如|如果|要是|万一|若是)""")
    private val correction = Regex("""^(?:改到|改为|改至|调整到|推迟到|提前到)""")

    fun continuesSentence(left: String, right: String): Boolean =
        condition.containsMatchIn(left.trimStart()) ||
            (correction.containsMatchIn(right.trimStart()) && MessageTime.hinted(left))

    fun cuts(text: String): List<Int> = transition.findAll(text).mapNotNull { m ->
        val left = text.take(m.range.first)
        val right = text.drop(m.range.first + 1).trimStart()
        (text.length - right.length).takeIf {
            blocked.containsMatchIn(left) && positive.containsMatchIn(right) &&
                !ChangeIntent.matches(left) && !ChangeIntent.matches(right)
        }
    }.toList()

    fun content(text: String) = text.replaceFirst(coordinator, "").trimStart()

    fun background(text: String): Boolean {
        val s = text.trim()
        if (ChangeIntent.matches(s) || positive.containsMatchIn(s)) return false
        return (s.endsWith("不用去了") && !s.contains("不是说")) || past.containsMatchIn(s) || chat.containsMatchIn(s) || others.containsMatchIn(s) ||
            (s.startsWith("隔壁班") && "不用" in s)
    }
}
