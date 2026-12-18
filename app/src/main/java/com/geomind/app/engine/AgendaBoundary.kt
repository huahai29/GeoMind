package com.geomind.app.engine

/** Detect parallel instructions without splitting a time range, list of objects or arrival note. */
internal object AgendaBoundary {
    private val comma = Regex("""[,，]\s*""")
    private val next = Regex("""^(?:然后|接着|之后|再|另外|另请|此外|还要|还有|午饭前|晚饭后|早饭后|中午|下午|上午|晚上|早上|今晚|明早|明晚|今天|明天|后天|(?:下|本)?周[一二三四五六日天]|[零〇一二两三四五六七八九十\d]{1,3}(?:点|时|[:：]\d{2}))""")
    private val verb = Regex("""提交|上交|交[费款作周报读材班论]|交.{1,10}作文|体检|开幕式|大会|测验|测试|讲座|补考|小组会议|领取|归还|上传|下载|打印|签到|开会|开组会|开班会|例会|参[加与]|体测|考试|答辩|集合|通知老师|打电话|寄出|发给|发送|办理|缴费|充值|打扫|预约|检查|登记|核[验对]|修订|更新|整理|归档|安装|搬运|清点|送还|取回|买药|还书|取快递|培训|汇报|复诊|取药|填写|打卡|取教材|跑步""")
    private val guard = Regex("""如果|假如|要是|听说|不用|不要|无需|不必|已经|刚刚|完成了|隔壁|室友|别人|他要|她要|取消|改为|改到|[？?]|(?:吗|么)$""")
    private val adjunct = Regex("""提前.{0,6}(?:到场|入场|签到|到达)|携带|带上|穿好|文件名|命名|逾期|以免""")

    fun action(s: String) = verb.containsMatchIn(s) && !guard.containsMatchIn(s)

    fun cuts(s: String): List<Int> {
        if (guard.containsMatchIn(s) || IntentSummary.irrelevant(s)) return emptyList()
        val marks = comma.findAll(s).toList()
        return buildList {
            var start = 0
            marks.forEachIndexed { i, mark ->
                val end = mark.range.last + 1
                val right = s.substring(end, marks.getOrNull(i + 1)?.range?.first ?: s.length)
                if (next.containsMatchIn(right) && !adjunct.containsMatchIn(right) &&
                    action(right) && action(s.substring(start, mark.range.first))) {
                    add(end)
                    start = end
                }
            }
        }
    }
}
