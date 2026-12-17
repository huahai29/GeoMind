package com.geomind.app.engine

/** 整条消息必须只含补充字段，任何未识别的分句都交回正常解析流程。 */
internal object CompletionFragment {
    private val separator = Regex("""[，,；;。\n]+""")
    private val unsafe = Regex("""改|换到|变更|不变|提前|另行|待定|应该|大概|好像|或|还是|不在|取消""")
    private val locationPrefix = Regex("""^(?:地点|教室|场地)\s*(?:在|是|为)?[：:]?\s*""")
    private val venue = Regex(
        """((?:[\p{IsHan}\d]{0,12}(?:楼|馆|中心|操场|礼堂|厅|会议室|教室|[一二三四五六]教)\s*)?(?:[A-Za-z]?\d{2,5}室?)?)"""
    )
    private val requirement = Regex(
        """(?:每组|每人|大家)?(?:请|务必)?(?:记得|需要|需|务必)?(?:携带|带上|准备好|(?<=[请得需要必组人家])带)""" +
            """\s*(?!队|你|我|他|她|大家|同学)[\p{IsHan}A-Za-z0-9、]{2,24}"""
    )
    private val scheduledTime = Regex(
        """(?:时间\s*(?:是|为|在)?[：:]?\s*)?((?:今天|明天|后天|大后天|(?:本|这|下|下下)?(?:周|星期)[一二三四五六日天]|(?:\d{4}年)?\d{1,2}月\d{1,2}[日号]?)\s*""" +
            """(?:(?:上午|下午|晚上|早上|中午|凌晨)[一二两三四五六七八九十\d]{1,2}[点时](?:半|\d{1,2}分)?|\d{1,2}[:：]\d{2}))"""
    )

    fun parse(text: String, sentAt: Long?): TaskPatch? {
        if (text.length > 160 || unsafe.containsMatchIn(text)) return null
        if (ChangeIntent.matches(text) || ChangeIntent.uncertainCancel(text)) return null
        val parts = text.trim().trimEnd('。', '！', '!').split(separator)
        if (parts.size !in 1..3) return null
        var place: String? = null
        var detail: String? = null
        var deadline: Long? = null
        for (part in parts) {
            val clause = part.trim()
            val location = locationPrefix.find(clause)?.let { clause.substring(it.range.last + 1).trim() }
            val label = location?.let(ClassroomNumber::display)?.takeIf { venue.matches(it) }
            val time = scheduledTime.matchEntire(clause)?.groupValues?.get(1)
            when {
                label != null && place == null -> {
                    if (label.isBlank() || CampusNotice.place("地点：$label", emptyList()).name != label) return null
                    place = label
                }
                time != null && deadline == null -> {
                    if (sentAt == null || sentAt <= 0L) return null
                    deadline = MessageTime.parse(time, sentAt)?.takeIf { it > sentAt } ?: return null
                }
                detail == null && requirement.matches(clause) && !MessageTime.hinted(clause) -> detail = clause
                else -> return null
            }
        }
        return TaskPatch(placeKeyword = place, detailAppend = detail, deadlineMillis = deadline)
    }
}
