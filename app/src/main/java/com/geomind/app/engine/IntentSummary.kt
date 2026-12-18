package com.geomind.app.engine

import com.geomind.app.diagnostics.Scrubber

/** Deterministic presentation only. Never let a date without a clock schedule an alarm. */
internal object IntentSummary {
    private val concern = Regex("^(?:[^，,。]{0,20}[，,])?(?:大家|同学们|各位)?(?:请|要|记得)?(?:注意保暖|注意身体|注意安全|多喝水|保重身体|照顾好自己|路上小心)[啊呀哦哈吧！!。]*$")
    private val third = Regex("^(?:小[一-龥]|老[一-龥]|他|她|他们|她们|我同学|我朋友|[一-龥]{2,3}同学)(?:明天|今天|后天|下周|周[一二三四五六日]|上午|下午|晚上|要去|将于)")
    private val delegated = Regex("帮我|帮他|帮她|请你|请大家|提醒他|提醒她|麻烦你|你记得|你要")
    private val relative = Regex("(?:大后天|后天|明天|今天|今晚|明晚|明早|今早|(?:下下|下|本|这)?(?:周|星期|礼拜)[一二三四五六日天])(?:凌晨|上午|中午|下午|晚上|早上)?(?:之?前)?")
    private val background = Regex("^(?:上周|上星期|昨天|前天)(?:老师)?(?:布置|安排|发)的")
    private val lead = Regex("^(?:(?:麻烦|请|大家|同学们|记得|别忘了|帮我|顺便|把|将|务必|你|出门前|有空|对了|[，, ])+)")
    private val target = Regex("(?:把|将)([^，,。]{2,16}?)(?:交给|交到|交至|提交给)")
    private val objectName = Regex("([一-龥A-Za-z]{1,12}?(?:申请|报名))系统")
    private val charge = Regex("充(?:值)?([一二三四五六七八九十百两零0-9.]+)(?:元|块)")
    private val encouragement = Regex("希望(?:他|她|他们|她们).{0,10}(?:顺利|通过|成功)")
    fun irrelevant(text: String): Boolean {
        if (delegated.containsMatchIn(text)) return false
        return concern.matches(text.trim()) || third.containsMatchIn(text.trim()) ||
            encouragement.containsMatchIn(text)
    }
    fun timeText(text: String): String = text.replaceFirst(background, "")
    fun partial(text: String, reference: Long?): String? {
        val hint = relative.findAll(text).singleOrNull()?.value ?: return null
        val day = MessageTime.date(text, reference)
        return "时间要求：" + hint + (day?.let { "（$it）" } ?: "")
    }
    fun amount(text: String): String? = charge.find(text)?.let { "充值金额：" + it.groupValues[1] + "元" }
    fun title(text: String): String {
        val plain = timeText(text).trim()
        val title = when {
            "电费" in plain && "轮到你" in plain -> "充值宿舍电费"
            "补一下" in plain && "缺" in plain && "银行卡复印件" in plain -> "补交银行卡复印件"
            "电子版" in plain && "作业" in plain && "发到" in plain -> "提交电子版作业"
            "宿舍" in plain && "电" in plain && charge.containsMatchIn(plain) -> "宿舍电费充值"
            "个人信息" in plain && "核对" in plain -> "核对个人信息"
            "实习协议" in plain && "交" in plain -> "提交实习协议"
            "困难认定" in plain && "材料" in plain ->
                "提交" + (if ("家庭经济困难" in plain) "家庭经济" else "") + "困难认定材料"
            "学生证" in plain && "照片" in plain && "发" in plain -> "发送学生证补办照片"
            "体检报告" in plain && "领取" in plain -> "领取体检报告"
            "老地方见" in plain -> "老地方见面" + if ("笔记本电脑" in plain) "，带笔记本电脑" else ""
            "带伞" in plain -> if ("出门" in plain) "出门带伞" else "带伞"
            "衣服" in plain && ("收回" in plain || "收衣服" in plain) -> "收衣服"
            "牛奶" in plain && "喝" in plain -> "喝牛奶"
            "垃圾" in plain && "带下去" in plain -> "带垃圾下楼"
            "文件袋" in plain && "拿" in plain -> "取文件袋"
            else -> objectName.find(plain)?.groupValues?.get(1)
                ?: target.find(plain)?.let { "提交" + it.groupValues[1] }
                ?: Regex("那个([一-龥]{2,10}小项目)").find(plain)?.takeIf { "群文件" in plain }?.let { "提交" + it.groupValues[1] }
                ?: plain.replaceFirst(relative, "").replaceFirst(lead, "").trimEnd('。','！','哈','呀','吧','哦')
        }
        return Scrubber.clean(title.takeIf { it.length >= 2 } ?: plain).take(40)
    }
}
