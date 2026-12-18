package com.geomind.app.engine

import java.time.format.DateTimeFormatter

/** 取件时限须有独立证据；到件时间、营业时间与取件码均不是包裹截止时间。 */
internal object DeliveryNoticeFields {
    private const val NUM = """(?:\d{1,2}|[零〇一二两三四五六七八九十]{1,3})"""
    private const val CLOCK = """(?:凌晨|上午|早上|中午|下午|晚上|晚)?\s*$NUM\s*(?:[:：]\s*\d{2}|[点时](?:半|${NUM}分)?)"""
    private const val DAY = """(?:大后天|后天|明天|明早|明晚|明日|今天|今日|今晚|今早|(?:下下|下|本|这)?(?:周|星期|礼拜)[一二三四五六日天]|(?:\d{4}[年/-])?\d{1,2}[月/-]\d{1,2}[日号]?)"""
    private const val WHEN = """(?:(?:$DAY\s*)?$CLOCK|$DAY)"""
    private const val PICK = """(?:取件|领取|取出|取货|提取|提货)"""
    private val dueBefore = Regex("""(?<![0-9/-])($WHEN)\s*(?:之|以)?前\s*(?:到店|完成|前来)?\s*$PICK""")
    private val dueAfter = Regex("""(?:取件|领取|取货)(?:截止(?:时间)?|期限)(?:为|至|到|是|[：:])?\s*($WHEN)""")
    // 不支持的日期宁可留空，不能把「下月1日下午6点」截成今天下午6点。
    private val eligibleLead = Regex("""(?:^|请|请于|请在|请您于|请您在|请务必于|必须于|须于|最晚|最迟|最晚于|最迟于|请务必|务必在|取件码)\s*$""")
    private val negated = Regex("""不必|不用|无需|不要求|不是|并非|请勿|千万别""")
    private val carrier = Regex("""(顺丰|中通|圆通|申通|韵达|极兔|京东|邮政|EMS)(?=的?(?:快递|快件|包裹|包邮|速运|速递))""", RegexOption.IGNORE_CASE)
    private val arrival = Regex("""已到(?:达)?|到达|存入|存放(?:在|至)|放在|放至|投递至|送达""")
    private val depot = Regex("""^\s*([\p{IsHan}A-Za-z0-9-]{0,30}?(?:菜鸟驿站|丰巢快递柜|丰巢柜|快递驿站|快递柜|快递点|快递站|代收点|快递服务站))""")
    private val openUntil = Regex("""((?:今天|今日|明天|明日)?营业(?:时间)?(?:截至|截止|至|到))\s*($CLOCK)""")
    private val pieces = Regex("""[，,。！？!?；;\n]+""")
    private val hourMinute = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)

    fun destination(text: String, moved: Boolean): String? {
        val tail = if (moved) text else arrival.find(text)?.let { text.substring(it.range.last + 1) } ?: return null
        return depot.find(tail)?.groupValues?.get(1)
    }
    fun carrier(text: String) = carrier.find(text)?.groupValues?.get(1)

    fun openingHours(text: String): String? = openUntil.find(text)?.let {
        it.groupValues[1] + (MessageTime.clockOnly(it.groupValues[2])?.format(hourMinute) ?: it.groupValues[2])
    }

    data class Cutoff(val millis: Long?, val uncertain: Boolean)
    fun pickupCutoff(text: String, reference: Long?): Cutoff {
        // 取件码不参与日期解析，只有与取件动作绑定的截止表达式才进入时间解析器。
        val clean = PickupCodes.prefixed.replace(text) { "取件码 " }
        val evidence = pieces.split(clean).filterNot(negated::containsMatchIn).flatMap { part ->
            (dueBefore.findAll(part).filter { eligibleLead.containsMatchIn(part.take(it.range.first)) } +
                dueAfter.findAll(part)).map { it.groupValues[1].trim() }.toList()
        }.distinct()
        if (evidence.isEmpty()) return Cutoff(null, false)
        val value = evidence.singleOrNull()?.replace("今日", "今天")?.replace("明日", "明天")
        val time = value?.takeUnless { reference == null && MessageTime.yearless(it) }?.let { MessageTime.parse(it, reference) }
        return Cutoff(time, time == null)
    }
}
