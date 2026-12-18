package com.geomind.app.engine

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.ZoneId

internal object MessageTime {
    val change = Regex("""统一改为|更改为|改到|调到|改为|调整[为到至]|变更为|变为|改期[至到为]|延期[至到]|推迟[到至]|提前[到至]|移至|改至|改在|改成|换成|换到|换至|顺延[到至]|延后[到至]""")
    private val absolute = Regex("""(?<!\d)(?:(\d{4})[年/-])?(\d{1,2})[月/-](\d{1,2})[日号]?(?!\d)""")
    private val thisMonth = Regex("""本月\s*(\d{1,2})[日号](?!楼|柜)""")
    private val week = Regex("""(下下|下|本|这)?(?:周|星期|礼拜)([一二三四五六日天])""")
    private val relative = Regex("""大后天|后天|明天|明早|明晚|今天|今晚|今早|昨天""")
    private val unknown = Regex("""周|星期|礼拜|下月|下个月|月底|月初|下次|另行|待定|假期|[一二三四五六七八九十\d]+(?:[年月日]|号(?!楼|柜))|[一二三四五六七八九十\d]+天后""")
    private const val NUMBER = """(?:\d{1,2}|[零〇一二两三四五六七八九十]{1,3})"""
    private val clock = Regex(
        """(?<![A-Za-z0-9])(?:(凌晨|上午|早上|中午|下午|晚上|早|晚))?\s*($NUMBER)\s*(?:[:：]\s*($NUMBER)(?!\d)|[点时]\s*(半|$NUMBER(?=分|[^\d一二三四五六七八九十]|$))?\s*分?)"""
    )

    fun target(text: String) = change.find(text)?.let { text.substring(it.range.last + 1).trim() } ?: text
    fun beforeChange(text: String) = change.find(text)?.let { text.substring(0, it.range.first) }

    private val subjectDate = Regex("${absolute.pattern}|${week.pattern}|${relative.pattern}|凌晨|上午|早上|中午|下午|晚上")
    private val subjectPrefix = Regex("""^(?:关于|另外|顺便通知|顺便|请注意[：:]?|通知[：:]|原定(?:于)?|的|[\s，、：:])+""")

    fun eventSubject(text: String): String {
        val clean = text.replace(subjectPrefix, "")
        val datePrefix = generateSequence(clean) { remaining ->
            val date = subjectDate.find(remaining)?.takeIf { it.range.first == 0 }
            val time = date ?: clock.find(remaining)?.takeIf {
                it.range.first == 0 && remaining.getOrNull(it.range.last + 1) == '的'
            }
            time?.let { remaining.substring(it.range.last + 1).replace(subjectPrefix, "") }
        }.last()
        val dateStart = subjectDate.find(datePrefix)?.range?.first ?: datePrefix.length
        val clockStart = clock.find(datePrefix)?.range?.first ?: datePrefix.length
        return datePrefix.take(minOf(dateStart, clockStart))
            .replace(Regex("""(?:原定(?:于)?|[从由]|在|于|的|[\s，、：:])+$"""), "")
    }
    fun leadingDate(text: String): String? = sequenceOf(thisMonth, absolute, week, relative)
        .mapNotNull { it.find(text.trimStart()) }.firstOrNull { it.range.first == 0 }?.value

    fun hasDateHint(text: String) = absolute.containsMatchIn(text) || relative.containsMatchIn(text) || unknown.containsMatchIn(text)
    fun yearless(text: String) = absolute.find(text)?.let { it.groupValues[1].isBlank() && "月" in it.value } == true
    // Carry a period only across consecutive clocks in the same half-day.
    fun continuationDate(day: String?, previous: String?, current: String): String? {
        if (day == null || previous == null || !ambiguousClock(current)) return day
        val prior = clock.findAll(previous).singleOrNull() ?: return day
        val next = clock.findAll(current).singleOrNull() ?: return day
        if (next.range.first != 0) return day
        val period = prior.groupValues[1]
        if (period !in setOf("上午", "下午", "晚上", "早上", "早", "晚")) return day
        val start = number(prior.groupValues[2]) ?: return day
        val end = number(next.groupValues[2]) ?: return day
        if (start !in 1..10 || end !in (start + 1)..11 || end - start > 3) return day
        if (period == "下午" && end > 6) return day
        return if (day.endsWith(period)) day else day + period
    }

    fun withoutLeadingTime(text: String): String {
        val rest = text.removePrefix(leadingDate(text).orEmpty()).trimStart()
        val time = clock.find(rest)?.takeIf { it.range.first == 0 } ?: return rest
        return rest.substring(time.range.last + 1).trimStart()
    }

    fun hasClock(text: String) = clock.containsMatchIn(text)
    fun clockOnly(text: String): LocalTime? = clock.matchEntire(text.trim())?.let { clockTime(it) }
    fun withoutClock(text: String) = clock.replace(text, "")
    fun hinted(text: String) = hasClock(text) || hasDateHint(text) ||
        Regex("凌晨|上午|早上|中午|下午|晚上").containsMatchIn(text)

    fun date(text: String, base: Long?): LocalDate? {
        val day = base?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
        val dates = absolute.findAll(text).toList()
        val months = thisMonth.findAll(text).toList()
        val weeks = week.findAll(text).toList()
        val days = relative.findAll(text).toList()
        val weekday = weeks.singleOrNull()?.takeIf { it.groupValues[1].isEmpty() }
        val repeatsWeekday = dates.size == 1 && weekday != null && days.isEmpty()
        if ((!repeatsWeekday || months.isNotEmpty()) && dates.size + weeks.size + days.size + months.size > 1) return null
        val remaining = relative.replace(week.replace(thisMonth.replace(absolute.replace(text, ""), ""), ""), "")
        if (unknown.containsMatchIn(remaining)) return null
        dates.firstOrNull()?.let {
            val (y, m, d) = it.destructured
            return try {
                val monthDay = MonthDay.of(m.toInt(), d.toInt())
                val year = y.toIntOrNull() ?: day?.let { reference ->
                    if (monthDay.isBefore(MonthDay.from(reference))) reference.year + 1 else reference.year
                } ?: if (yearless(text)) LocalDate.now().year else return null
                monthDay.takeIf { it.isValidYear(year) }?.atYear(year)?.takeIf {
                    !repeatsWeekday || weekday?.let { dayName -> weekdayNumber(dayName.groupValues[2]) } == it.dayOfWeek.value
                }
            } catch (_: DateTimeException) {
                null
            }
        }
        day ?: return null
        months.singleOrNull()?.let { return runCatching { day.withDayOfMonth(it.groupValues[1].toInt()) }.getOrNull() }
        weeks.firstOrNull()?.let {
            val (prefix, dow) = it.destructured
            val delta = weekdayNumber(dow) - day.dayOfWeek.value
            val offset = when (prefix) {
                "下下" -> 14
                "下" -> 7
                "" -> if (delta < 0) 7 else 0
                else -> 0
            }
            return day.plusDays((delta + offset).toLong())
        }
        return day.plusDays(when (days.firstOrNull()?.value) {
            "大后天" -> 3L
            "后天" -> 2L
            "明天", "明晚", "明早" -> 1L
            "昨天" -> -1L
            else -> 0L
        })
    }

    data class Schedule(val start: Long, val rangeText: String? = null)

    /** 只调整时刻时沿用已确认的活动日期，而不是消息到达日。 */
    fun onOriginalDay(clause: String, reference: Long?, original: Long?): Long? {
        if (reference == null || original == null || !change.containsMatchIn(clause) || hasDateHint(clause)) return null
        return schedule(clause, original)?.start
    }

    /** 只比对原场次：日期单独出现时比较本地日，给出钟点时再比较时分。 */
    fun matchesOccurrence(original: String?, reference: Long?, deadline: Long?): Boolean {
        if (original == null) return true
        val dated = hasDateHint(original)
        val timed = hasClock(original)
        if (!dated && !timed) return true
        val instant = deadline ?: return false
        val whenLocal = Instant.ofEpochMilli(instant).atZone(ZoneId.systemDefault())
        if (dated && (reference == null && yearless(original) || date(original, reference) != whenLocal.toLocalDate()))
            return false
        if (!timed) return true
        val expected = schedule(original, if (dated) reference else instant)?.start ?: return false
        return expected / 60_000L == instant / 60_000L
    }

    fun reviewHint(deadline: Long?, change: Boolean = false, nowMillis: Long = System.currentTimeMillis()): String {
        if (deadline == null) return if (change) "请核对新的日期和时间" else "请核对日期和时间"
        val year = Instant.ofEpochMilli(deadline).atZone(ZoneId.systemDefault()).year
        val note = if (deadline <= nowMillis) "已过期，跨年请手动改年份" else "请确认年份"
        return "无发送时间，暂按 $year 年推断，$note"
    }

    fun ambiguousClock(clause: String): Boolean = clock.findAll(target(clause)).any { time ->
        val (period, hour, colonMinutes) = time.destructured
        period.isEmpty() && colonMinutes.isEmpty() && number(hour)?.let { it in 1..12 } == true
    }

    fun clockForReview(clause: String): LocalTime? {
        if (ambiguousClock(clause)) return null
        val candidate = target(clause)
        val single = clock.findAll(candidate).take(2).singleOrNull() ?: return null
        return clockTime(single)
    }

    fun incompleteReview(clause: String, reference: Long?, change: Boolean = false): String {
        if (ambiguousClock(clause)) return "原文未说明上午或下午，请核对具体时刻"
        val value = clockForReview(clause)
        if (value != null && date(target(clause), reference) == null)
            return "已识别时刻 $value，请核对日期"
        if (value == null && hasDateHint(clause) && date(target(clause), reference) != null && !hasClock(clause))
            return "已识别日期，请核对具体时刻"
        return reviewHint(null, change)
    }

    fun parse(clause: String, base: Long?): Long? = schedule(clause, base)?.takeIf { it.rangeText == null }?.start

    fun hasExplicitRange(text: String): Boolean {
        val parts = clock.findAll(target(text)).take(3).toList()
        return parts.size == 2 && parts.first().groupValues[1].isNotEmpty() &&
            RANGE_SEPARATOR.matches(target(text).substring(parts[0].range.last + 1, parts[1].range.first).trim())
    }

    fun schedule(clause: String, base: Long?): Schedule? {
        val text = target(clause)
        if (change.containsMatchIn(text)) return null
        val matches = clock.findAll(text).take(3).toList()
        val first = matches.firstOrNull() ?: return null
        val end = matches.getOrNull(1)
        if (matches.size > 2 || (end != null && !RANGE_SEPARATOR.matches(text.substring(first.range.last + 1, end.range.first).trim()))) {
            return null
        }
        val before = beforeChange(clause).orEmpty()
        // 只改钟点时继承原日期，目标明确给出日期时不再参考原日期。
        val dateText = if (hinted(clock.replace(text, ""))) text else before + text
        val day = date(dateText, base) ?: return null
        val startClock = clockTime(first) ?: return null
        val start = day.atTime(startClock).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (end == null) return Schedule(start)
        val inheritedPeriod = first.groupValues[1].takeIf { end.groupValues[3].isEmpty() }.orEmpty()
        val endClock = clockTime(end, inheritedPeriod) ?: return null
        // 没有明确跨日信息时，不将倒序时间解释为次日。
        if (endClock <= startClock) return null
        return Schedule(start, text.substring(first.range.first, end.range.last + 1).trim())
    }

    private val RANGE_SEPARATOR = Regex("""[-–—~～至到－]+""")

    private fun weekdayNumber(value: String): Int = "一二三四五六日天".indexOf(value).coerceAtMost(6) + 1

    private fun clockTime(match: MatchResult, inheritedPeriod: String = ""): LocalTime? {
        val (period, rawHour, colonMinutes, pointMinutes) = match.destructured
        var hour = number(rawHour) ?: return null
        val minute = when (val m = colonMinutes.ifEmpty { pointMinutes }) {
            "" -> 0
            "半" -> 30
            else -> number(m) ?: return null
        }
        when (period.ifEmpty { inheritedPeriod }) {
            "中午" -> if (hour in 1..3) hour += 12 else if (hour !in 11..13) return null
            "下午", "晚上", "晚" -> if (hour in 1..11) hour += 12
            "凌晨" -> if (hour == 12) hour = 0
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    fun number(value: String): Int? {
        value.toIntOrNull()?.let { return it }
        val digits = "零一二三四五六七八九"
        val normalized = value.replace('两', '二').replace('〇', '零')
        if (normalized.length == 1 && normalized != "十") return digits.indexOf(normalized).takeIf { it >= 0 }
        val tens = normalized.substringBefore('十', "无")
        val ones = normalized.substringAfter('十', "无")
        if (tens.length > 1 || ones.length > 1) return null
        val tensValue = if (tens.isEmpty()) 1 else digits.indexOf(tens)
        val onesValue = if (ones.isEmpty()) 0 else digits.indexOf(ones)
        return if (tensValue < 0 || onesValue < 0) null else tensValue * 10 + onesValue
    }
}
