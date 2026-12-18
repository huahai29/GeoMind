package com.geomind.app.engine

internal data class CampusAssignment(
    val title: String,
    val platform: String?,
    val physicalPlace: String?,
    val details: List<String>
) {
    companion object {
        private const val OBJECT = """[\p{IsHan}A-Za-z0-9·]{1,26}?(?:实验报告|报告|作文|论文|作业|课程设计)"""
        private const val SUBMISSION_FOLLOWS = """(?=\s*(?:请|需要|须|应|要|提交|上传|上交|交到))"""
        private val markedSubject = Regex("""(?:把|将)($OBJECT)$SUBMISSION_FOLLOWS""")
        private val trailingSubject = Regex("""(?:提交|上传|上交|交)($OBJECT)(?=至|到|[，,。；;]|$)""")
        private val leadingSubject = Regex("""^($OBJECT)$SUBMISSION_FOLLOWS""")
        private val submission = Regex("""提交|上传|上交|交到|交(?=.{1,12}作文)""")
        private val destination = Regex("""(?:提交|上传)(?:至|到)|交到""")
        private val platforms = Regex("""^(?:学习通|雨课堂|中国大学MOOC|腾讯文档|教务系统|课程平台|[^\s，,。；;]{1,35}邮箱)""")
        private val office = Regex("""^[\p{IsHan}A-Za-z0-9]{0,25}?(?:教务处|教务办|办公室(?:[A-Z]?\d{2,6})?|教室(?:[A-Z]?\d{2,6})?)""")
        private val fileName = Regex("""(?:文件命名(?:为)?|文件名(?:为)?)([^，,。；;\n]+)""")
        private val late = Regex("""逾期(?:不再接收|不收|不接受|不计[^\s，,。；;]*)""")
        private val negative = Regex("""(?:已|已经|刚)(?:提交|上传|上交)|无需(?:提交|上传|上交)|不用(?:提交|上传|上交)|[吗么？?][\s。]*$""")

        fun from(clause: String): CampusAssignment? {
            if (negative.containsMatchIn(clause.substringBefore("，已经提交")) || !submission.containsMatchIn(clause)) return null
            val body = CampusAgenda.startText(clause).replaceFirst(Regex("""^[0-9]{1,2}[.、]"""), "")
            val match = markedSubject.find(body) ?: leadingSubject.find(body) ?: trailingSubject.find(body) ?: return null
            val raw = match.groupValues[1].takeUnless(MessageTime::hinted) ?: return null
            if (!MessageTime.hasClock(body) && !MessageTime.hasDateHint(body)) return null
            val receiver = destination.find(body)?.let { body.substring(it.range.last + 1).trimStart() }.orEmpty()
            val link = platforms.find(receiver)?.value
            val officePlace = office.find(receiver)?.value.takeIf { link == null }
            return CampusAssignment("提交$raw", link, officePlace, listOfNotNull(
                link?.let { "提交平台：$it" },
                fileName.find(body)?.groupValues?.get(1)?.trim()?.let { "文件命名：$it" },
                late.find(body)?.value
            ))
        }
    }
}
