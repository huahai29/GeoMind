package com.geomind.app.engine

/** Recognize short parallel instructions and format already detected actions. */
internal object CampusActionTitle {
    // Only compact imperatives with an explicit sequence or time marker. No inferred alarm.
    private const val OBJECT_VERBS = "更新|整理|归档|清点|安装|领取|核验|预约|取回|寄出|送还|修订|搬运|归还|登记|上传|下载|检查"
    private val instruction = Regex("""^(?:请先|先|(?:今天|明天|后天|明早|明晚|今晚|上午|下午|晚上|中午)(?:请|要|务必|记得|去)?)($OBJECT_VERBS)([\p{IsHan}A-Za-z0-9]{2,12})$""")
    private val descriptive = Regex("""了|过|完|吗|没|不|的|后|之前|之后|能否|是否|可能|成功|失败|结束|通知|时间|结果|情况|注意|要求|需要|很|容易|困难|太|真|好难|好累""")

    fun instructionTitle(text: String): String? {
        val match = instruction.matchEntire(text) ?: return null
        val obj = match.groupValues[2]
        if (descriptive.containsMatchIn(obj) || MessageTime.hinted(obj)) return null
        return match.groupValues[1] + obj
    }

    private val lead = Regex("""^(?:另外|之后|然后|接着|再|另请|请先|先|请|还得|记得|别忘了|午饭前|晚饭后|上午|下午|早上|晚上|中午|前|之前|务必|去|要)\s*""")
    private val action = Regex("""^(?:${OBJECT_VERBS}|提交|打印|核对|交|买|复诊|体检|集合|签到|还书|打电话给)[\p{IsHan}A-Za-z0-9]{0,16}$""")
    private val submissionObjects = setOf("周记", "作业", "报告", "读书笔记", "实验报告")
    private val mail = Regex("""^把([\p{IsHan}A-Za-z0-9]{2,12})寄出$""")

    fun concise(masked: String, place: String?): String? {
        var text = MessageTime.withoutLeadingTime(masked.trim())
        if (!place.isNullOrBlank()) {
            for (prefix in listOf("在", "到", "去", "前往")) {
                text = text.removePrefix(prefix + place).trimStart()
            }
        }
        while (lead.containsMatchIn(text)) text = text.replaceFirst(lead, "")
        if (descriptive.containsMatchIn(text)) return null
        mail.matchEntire(text)?.let { return "寄出" + it.groupValues[1] }
        if (text.startsWith("进行") && text.endsWith("测试")) return text.removePrefix("进行")
        if (text == "集合") return "集合"
        if (text.endsWith("体检") && text.startsWith("去校医院")) return "体检"
        if (text.length < 2 || !action.matches(text)) return null
        return if (text.startsWith("交") && text.substring(1) in submissionObjects) "提交" + text.drop(1) else text
    }
}
