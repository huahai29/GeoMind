package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

internal object CampusNotice {
    private val mention = Regex("""^(?:@\s*(?:全体成员|所有人)\s*[,，:：]?\s*)+""")
    private val summaryPrefix = Regex("""^\s*[\[［(（【]?\s*\d+\s*条(?:新消息)?\s*[\]］)）】]\s*""")
    private val sender = Regex("""^([^:：\r\n]{1,48})[：:]\s*(?=\S)""")
    private val role = Regex("""学委|学习委员|班长|团支书|辅导员|教学秘书|任课老师|老师|课代表|助教|群管理员""")
    private val countedSender = Regex("""[（(]\s*\d+\s*条(?:新消息)?\s*[）)]$""")
    private val separator = Regex("""[；;。！？\r\n]+|[，,]\s*(?=另外|此外|还有|另通知|另有|(?:志愿服务)?培训会|年级大会)""")
    private val eventWords = Regex("""志愿服务培训会|大学物理实验课?|大物实验课?|量子物理实验课?|物理实验课?|实验报告|高数作业|体测补测|年级大会|年级会议|培训会|培训讲座|班会|宣讲会|讲座|面试|答辩|体测""")
    private val classSubject = Regex("""实验(?:课)?(?:[（(].*[)）])?$|课$|调课|换教室|教室调整""")
    private val studySubject = Regex("""作业|报告|论文|考试|补交|提交""")
    private val generic = setOf("作业", "报告", "实验", "课程", "课", "通知", "活动", "校园通知")
    private val datedSender = Regex("""^(?:(\d{4})年)?(\d{1,2})月(\d{1,2})日\s+(?=(?:${role.pattern})[：:])""")
    private val requirement = Regex("""^(?:请)?(?:记得带|必带|携带|需带|请带|带上|请准备|记得准备)""")

    data class PastedGroup(val text: String, val dayAnchor: Long?)

    fun cleanEnvelope(line: String, qq: Boolean = false): String {
        var body = line.trim().replace(summaryPrefix, "").replace(mention, "")
        val prefix = sender.find(body)
        if (prefix != null) {
            val name = prefix.groupValues[1].trim()
            val qqSender = qq && name.any { it.isLetter() } &&
                !MessageTime.hinted(name) && !eventWords.containsMatchIn(name) && !studySubject.containsMatchIn(name)
            if (role.matches(name) || countedSender.containsMatchIn(name) || qqSender) {
                body = body.substring(prefix.range.last + 1).replace(mention, "")
            }
        }
        return body.trim()
    }

    fun clauses(text: String): List<String> = buildList {
        text.split(separator).map { cleanEnvelope(it) }.filter { it.isNotBlank() }.forEach { line ->
            val previous = lastOrNull()
            if (previous != null && eventWords.containsMatchIn(previous) && requirement.containsMatchIn(line) && !MessageTime.hinted(line)) {
                set(lastIndex, "$previous，$line")
            } else add(line)
        }
    }

    fun pastedGroups(text: String, referenceMillis: Long?): List<PastedGroup> {
        val zone = ZoneId.systemDefault()
        val reference = referenceMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
        val groups = mutableListOf<PastedGroup>()
        val lines = mutableListOf<String>()
        var anchor: Long? = null
        fun flush() {
            if (lines.isEmpty()) return
            groups.add(PastedGroup(lines.joinToString("\n"), anchor))
            lines.clear()
        }
        text.split('\n', '；', ';').forEach { raw ->
            val line = raw.trim()
            val header = datedSender.find(line)
            if (header == null) {
                if (line.isNotEmpty()) lines.add(line)
            } else {
                flush()
                anchor = runCatching {
                    val (year, month, day) = header.destructured
                    val date = MonthDay.of(month.toInt(), day.toInt())
                    val inferred = if (date.isAfter(MonthDay.from(reference))) reference.year - 1 else reference.year
                    val selectedYear = year.toIntOrNull() ?: inferred
                    date.takeIf { it.isValidYear(selectedYear) }?.atYear(selectedYear)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
                }.getOrNull()
                lines.add(line.substring(header.range.last + 1))
            }
        }
        flush()
        return groups
    }

    fun category(subject: String): TaskCategory = when {
        studySubject.containsMatchIn(subject) -> TaskCategory.STUDY
        classSubject.containsMatchIn(subject) -> TaskCategory.CLASS_VENUE
        else -> TaskCategory.LIFE
    }

    fun name(value: String): String = value.trim().trim('《', '》', '「', '」', '。', '！', '!').removeSuffix("课")
        .let { if (it == "大学物理实验") "大物实验" else it }

    fun specificName(title: String): String? = name(title).takeIf { it.length >= 2 && it !in generic }

    fun inferTitle(clause: String, subject: String): String {
        val clean = subject.trim().trim('《', '》', '「', '」')
        if (clean.length in 2..32 && (classSubject.containsMatchIn(clean) || studySubject.containsMatchIn(clean) ||
                eventWords.matches(clean))) return clean
        return eventWords.find(clause)?.value ?: "校园通知"
    }
}
