package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId

internal object CampusNotice {
    private val mention = Regex("""^(?:[@＠]\s*(?:全体成员|所有人)\s*[,，:：]?\s*)+""")
    private val summaryPrefix = Regex("""^\s*[\[［(（【]?\s*\d+\s*条(?:新消息)?\s*[\]］)）】]\s*""")
    private val sender = Regex("""^([^:：\r\n]{1,48})[：:]\s*(?=\S)""")
    private val role = Regex("""学委|学习委员|班长|团支书|辅导员|教学秘书|任课老师|老师|课代表|助教|群管理员""")
    private val countedSender = Regex("""[（(]\s*\d+\s*条(?:新消息)?\s*[）)]$""")
    private val eventWords = Regex("""毕业照|毕业合影|例会|志愿服务培训会|大学物理实验课?|大物实验课?|量子物理实验课?|物理实验课?|实验报告|高数作业|体测补测|体质健康测试|体能测试|年级大会|年级会议|培训会|培训讲座|班会|宣讲会|讲座|面试|答辩|体测|迎新""")
    private val classSubject = Regex("""实验(?:课)?(?:[（(].*[)）])?$|课$|调课|换教室|教室调整""")
    private val studySubject = Regex("""作业|报告|论文|考试|补交|提交""")
    private val generic = setOf("作业", "报告", "实验", "课程", "课", "通知", "活动", "校园通知")
    private val datedSender = Regex("""^(?:(\d{4})年)?(\d{1,2})月(\d{1,2})日\s+(?=(?:${role.pattern})[：:])""")
    private val requirement = Regex("""^(?:请)?(?:记得带|必带|携带|需带|请带|带上|请准备|记得准备)""")

    data class PastedGroup(val text: String, val dayAnchor: Long?)

    fun cleanEnvelope(line: String, qq: Boolean = false): String {
        var body = line.trim().replace(summaryPrefix, "").replace(mention, "")
        if (isSupplement(body)) return body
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

    private const val EVENT = "毕业照|毕业合影|例会|班会|体测|体质健康测试|体能测试|面试|答辩|宣讲会|实验|课程|调课|停课|作业|报告|讲座|会议|打印|年级大会|年级会议|培训会|培训讲座"
    private val event = Regex(EVENT)
    private val strongEvent = Regex("班会|体测|体质健康测试|体能测试|面试|答辩|宣讲会|讲座|会议|迎新|停课|调课|物理实验|实验课")
    private val note = Regex("""^(?:(?:另外|此外)[，,]?\s*)?(?:请|务必|记得|必须)?(?:提前|按时|准时)?(?:携带|带上|需带|必带|记得带|签到|互相转告|保持安静|穿运动鞋)""")
    private val heading = Regex("""^(?:【[^】]+】\s*)?(?:(?:各位(?:同学|老师)|同学们|大家)[，,：:！! ]*)?(?:通知如下|安排如下|请互相转告|请查收|收到请回复)[：:。！! ]*$""")
    private val timeLabel = """(?:活动时间|上课时间|开始时间|截止时间|新时间|时间|日期)\s*[:：]"""
    private val placeLabel = """(?:活动地点|上课地点|集合地点|新地点|地点|场地|教室)\s*[:：]"""
    private val field = Regex("^(?:$timeLabel|$placeLabel|(?:备注|要求|注意事项|材料)\\s*[:：])")
    private val unattachedField = Regex("^(?:另外|此外|另有|还有)\\s*(?:$timeLabel|$placeLabel)")
    private val clauseBoundary = Regex("""[；;。！？!?\n\r]+|[，,]\s*(?=(?:(?:另外|此外|还有|另通知|另有|其次|同时)|(?:志愿服务)?培训会|年级大会|(?:$EVENT)(?:补测|复试|课)?\s*(?:今天|明天|后天|周[一二三四五六日天]|\d{1,4}[年月日:：点])))""")
    private val markedTime = Regex("""(?:^|[\s，,：:])$timeLabel\s*([^\r\n，,；;。]+)""")
    private val markedPlace = Regex("""(?:^|[\s，,：:])$placeLabel\s*([^\r\n，,；;。！？]+)""")
    private val preciseVenue = Regex("""(?:图书馆|教学楼|实验楼|号楼|学武楼|体育馆)(?:[一二三四五六七八九十\d]+[层楼](?:报告厅)?|[A-Za-z]?\d{2,5}|报告厅)|(?:学校|校园|校区)?[东南西北]门""")
    private val venue = Regex("""[\p{IsHan}A-Za-z0-9]{0,24}(?:学校[东南西北]门|中心|会堂|礼堂|报告厅|会议室|体育馆|田径场|操场|图书馆|教学楼|实验楼|教室|办公室|校医院|文印店|号楼|楼(?=\s*[A-Za-z]?\d{2,6})|[一二三四五六]教|打印店|驿站|丰巢柜)\s*(?:[A-Za-z]?\d{1,6}(?:室|号)?|[一二三四五六七八九十][楼层])?|[A-Za-z]\d{2,6}(?:室|号)?""")
    private val destination = Regex("""(?:在|前往|去|到达|移至|改至|换到|调到|改到|调至|于|到)\s*([^在到，,。；;\n\r！？]{2,40}?)(?=举行|召开|进行|开始|集合|签到|报到|参加|还书|归还|上课|(?<=[0-9室])上(?=.{1,16}课)|(?<=[厅馆室楼0-9])开(?=.{1,18}会)|开会|提交|领取|办理|打印|整理|复诊|体检|拿回|的(?=.{1,12}课)|[，,。；;\n\r！？]|$)""")
    private val alternative = Regex("""或|任选|待定|待通知|二选一|[/／、]|[馆厅楼室场](?:和|及|与)""")
    private val nonVenue = Regex("""原定|原在|取消|不再|不在|不是|可能|拟定|待定|请勿|不要|无需|群里|群内|线上|腾讯会议""")
    private val entryPrefix = Regex("""^(?:(?:[（(]?\d{1,2}[.、）)]|[一二三四五六七八九十]+、)\s*|[-•]\s*)?""")

    fun startsEvent(text: String): Boolean {
        val value = entryPrefix.replaceFirst(text.trim(), "")
        if (value.length < 2 || field.containsMatchIn(value) || heading.matches(value) || note.containsMatchIn(value)) return false
        return event.containsMatchIn(value) ||
            CampusAgenda.title(value) != null || CampusAssignment.from(value) != null ||
            ("迎新" in value && MessageTime.hasClock(value) && destination.containsMatchIn(value)) ||
            ("活动" in value && MessageTime.hinted(value)) ||
            (Regex("""图书馆|打印店""").containsMatchIn(value) && MessageTime.hinted(value))
    }

    private val arrival = Regex("""^(?:请|大家|请大家)?提前.{1,5}分钟(?:到|签到|入场)""")
    fun isSupplement(text: String): Boolean = arrival.containsMatchIn(text) || field.containsMatchIn(text) || note.containsMatchIn(text) ||
        requirement.containsMatchIn(text)

    data class ScopedClause(
        val text: String, val evidence: String, val dateContext: String? = null,
        val question: Boolean = false
    )

    fun clauses(raw: String, canContinue: (String) -> Boolean = ::startsEvent): List<String> =
        scopedClauses(raw, canContinue).map(ScopedClause::text)

    fun scopedClauses(raw: String, canContinue: (String) -> Boolean = ::startsEvent): List<ScopedClause> = buildList {
        val text = raw.replace("\r\n", "\n")
        var previousEnd = 0
        val boundaries = clauseBoundary.findAll(text).filter { match ->
            val left = previousEnd
            previousEnd = match.range.last + 1
            match.value !in listOf("；", ";") || !ClauseScope.continuesSentence(
                text.substring(left, match.range.first), text.substring(previousEnd, minOf(text.length, previousEnd + 16))
            )
        }.map {
            Triple(it.range.first, it.range.last + 1, it.value)
        }.toMutableList()
        val hardBounds = listOf(0) + boundaries.flatMap { listOf(it.first, it.second) } + text.length
        hardBounds.chunked(2).forEach { (left, right) ->
            CampusAgenda.weakBoundaries(text.substring(left, right)).forEach { cut ->
                val end = left + cut
                // 逗号是分隔符，不应留作上一项的尾词。
                var previous = end - 1
                while (previous >= left && text[previous].isWhitespace()) previous--
                val start = if (previous >= left && text[previous] in ",，") previous else end
                boundaries += Triple(start, end, "")
            }
        }
        var start = 0
        var sectionStart = 0
        var acceptsSupplement = false
        var agendaDate: String? = null
        fun accept(end: Int, separator: String) {
            val evidence = text.substring(start, end).trim()
            val part = ClauseScope.content(evidence.lines().joinToString("\n") { cleanEnvelope(it) }.trim())
            if (part.length >= 2) {
                when {
                    ClauseScope.background(part) || unattachedField.containsMatchIn(part) -> {
                        acceptsSupplement = false
                        agendaDate = null
                    }
                    isSupplement(part) -> if (acceptsSupplement && isNotEmpty()) {
                        val expanded = text.substring(sectionStart, end).trim()
                        set(lastIndex, last().copy(
                            text = expanded.lines().joinToString("\n") { cleanEnvelope(it) }, evidence = expanded))
                    }
                    else -> {
                        val timed = !ChangeIntent.matches(part) && (CampusAgenda.verifiedAction(part) ||
                            (AgendaBoundary.action(part) && MessageTime.hasClock(part)))
                        val knownDate = MessageTime.leadingDate(CampusAgenda.startText(part).removePrefix("我们班"))
                        val inherited = if (timed && knownDate == null && !MessageTime.hasDateHint(part)) {
                            MessageTime.continuationDate(agendaDate, lastOrNull()?.text, part)
                        } else null
                        add(ScopedClause(part, evidence, inherited, separator.any { it == '?' || it == '？' }))
                        sectionStart = start
                        acceptsSupplement = canContinue(part)
                        if (!timed || (knownDate == null && MessageTime.hasDateHint(part))) agendaDate = null
                        else if (knownDate != null) agendaDate = knownDate
                    }
                }
            }
            if (separator.count { it == '\n' } >= 2) {
                acceptsSupplement = false
                agendaDate = null
            } else if (separator.any { it in "。！？!?" }) agendaDate = null
        }
        for ((end, next, separator) in boundaries.sortedBy { it.first }) {
            accept(end, separator)
            start = next
        }
        accept(text.length, "")
    }

    fun timeText(text: String): String {
        val fields = markedTime.findAll(text).toList()
        if (fields.isEmpty()) return text
        val values = fields.map { it.groupValues[1].trim() }.distinct().joinToString("，")
        if (MessageTime.hasDateHint(values)) return values
        val heading = MessageTime.target(text.substring(0, fields.first().range.first))
        val dateContext = MessageTime.withoutClock(heading)
        return if (MessageTime.hasDateHint(dateContext)) "$dateContext，$values" else values
    }

    data class Place(val name: String? = null, val uncertain: Boolean = false)

    fun place(text: String, known: List<PlaceEntity>): Place {
        fun resolve(value: String, explicit: Boolean): String? {
            val raw = value.trim().replace(Regex("""(?:举行|召开|进行|上课|开始|集合|签到|报到).*$"""), "").trim()
            val label = ClassroomNumber.display(raw)
            if (label.isEmpty() || nonVenue.containsMatchIn(label) || MessageTime.hinted(label)) return null
            // 有房号时必须整段匹配，避免楼名、短房号或其他楼栋抢占坐标。
            if (ClassroomNumber.hasRoom(label)) {
                val matches = TaskUpdateEngine.placeCandidates(label, known)
                return matches.singleOrNull()?.name ?: label
            }
            if (label.matches(preciseVenue)) return label
            val matching = known.flatMap { place ->
                (listOf(place.name) + place.aliases.split(',', '，')).map(String::trim)
                    .filter { it.isNotEmpty() && label.contains(it, ignoreCase = true) }
                    .map { it to place.name }
            }
            matching.maxOfOrNull { it.first.length }?.let { length ->
                val candidates = matching.filter { it.first.length == length }.map { it.second }.distinct()
                if (candidates.size == 1) return candidates.single()
            }
            if (label.matches(venue)) return label
            return label.takeIf {
                explicit && it.length in 2..32 &&
                    it.matches(Regex("""[\p{IsHan}A-Za-z0-9·（）() -]+"""))
            }
        }
        fun choose(values: List<String>, explicit: Boolean): Place {
            if (values.isEmpty()) return Place()
            if (values.any(alternative::containsMatchIn)) return Place(uncertain = true)
            val candidates = values.mapNotNull { resolve(it, explicit) }.distinctBy(ClassroomNumber::key)
            return Place(candidates.singleOrNull(), candidates.size > 1 || (explicit && candidates.isEmpty()))
        }
        val locations = markedPlace.findAll(text).toList()
        if (locations.isEmpty() && preciseVenue.containsMatchIn(text) &&
            text.length <= 32 && !alternative.containsMatchIn(text) && !nonVenue.containsMatchIn(text) &&
            !MessageTime.hinted(text) && text.matches(preciseVenue)) {
            return Place(ClassroomNumber.display(text))
        }
        val eventAnchor = strongEvent.find(text)?.range?.last ?: -1
        val directions = destination.findAll(text)
            .filterNot { match -> Regex("""(?:原定|原|不再|不|请勿|不要|无需|别)$""").containsMatchIn(text.substring(maxOf(0, match.range.first - 2), match.range.first)) }
            .map { it.groupValues[1] }.toList()
        val afterEvent = locations.filter { it.range.last > eventAnchor }
            .map { it.groupValues[1] }
        // 带事件正文的地点优先于开头的场地说明。两个明确地点冲突时留给用户核对。
        val explicit = choose(afterEvent, explicit = true)
        val linked = choose(directions, explicit = false)
        if (linked.uncertain || explicit.uncertain) return Place(uncertain = true)
        if (explicit.name != null && linked.name != null && !ClassroomNumber.same(explicit.name, linked.name)) return Place(uncertain = true)
        if (explicit.name != null) return explicit
        if (linked.name != null) return linked
        if (locations.isNotEmpty()) return choose(locations.map { it.groupValues[1] }, explicit = true)
        if (nonVenue.containsMatchIn(text) || alternative.containsMatchIn(text)) return Place(uncertain = true)
        val normalized = ClassroomNumber.inSentence(text)
        val mentions = venue.findAll(normalized).map { match ->
            val value = match.value.substringAfterLast("在")
            if (ClassroomNumber.hasRoom(value) &&
                (match.range.first == 0 || normalized[match.range.first - 1].isWhitespace())) {
                return@map TaskUpdateEngine.matchKnownPlace(value, known)?.name ?: value
            }
            // 正文宽匹配可能包含地点前的动词或任务名，只保留可识别的场地及房号。
            Regex("""(?:实验楼|图书馆|体育馆|南区操场|北区操场|打印店|[一二三四五六]教)\s*[A-Za-z]?\d*""")
                .find(value)?.value?.trim() ?: value.takeIf { it.matches(Regex("""[A-Za-z]\d{2,6}""")) }
        }.filterNotNull().toList()
        // 没有明确句式时，只接受唯一的已登记地点或唯一的地名。
        val registered = known.filter { place ->
            (listOf(place.name) + place.aliases.split(',', '，')).map(String::trim)
                .any { name -> name.isNotEmpty() && !ClassroomNumber.hasRoom(name) && text.contains(name, ignoreCase = true) }
        }.map { it.name }
        val all = (registered + mentions).distinctBy { ClassroomNumber.key(it).lowercase() }
        val found = all.filterNot { short ->
            !ClassroomNumber.hasRoom(short) && all.any { it != short && it.contains(short, ignoreCase = true) }
        }
        return Place(found.singleOrNull(), found.size > 1)
    }

    fun pastedGroups(text: String, referenceMillis: Long?, nowMillis: Long = System.currentTimeMillis()): List<PastedGroup> {
        val zone = ZoneId.systemDefault()
        val reference = referenceMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val groups = mutableListOf<PastedGroup>()
        val lines = mutableListOf<String>()
        var anchor: Long? = null
        fun flush() {
            if (lines.isEmpty()) return
            groups.add(PastedGroup(lines.joinToString("\n"), anchor))
            lines.clear()
        }
        text.lines().forEach { raw ->
            val line = raw.trim()
            val header = datedSender.find(line)
            if (header == null) {
                if (line.isNotEmpty() || lines.isNotEmpty()) lines.add(line)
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

    private val courseName = Regex("""的([\p{IsHan}A-Za-z]{2,16}课)(?:正常|照常)进行""")
    private val deliverable = Regex("""把([^，,。]{2,16}(?:视频|文档|材料))(剪辑|整理|制作)好发给""")
    fun deliverableTitle(text: String): String? = deliverable.find(text)?.let {
        it.groupValues[2] + "并发送" + it.groupValues[1]
    }

    fun inferTitle(clause: String, subject: String): String {
        courseName.find(clause)?.let { return it.groupValues[1] }
        deliverableTitle(clause)?.let { return it }
        Regex("""(?:开|参加|举行|进行|召开)([\p{IsHan}]{2,16}(?:宣讲会|答辩))""").find(clause)
            ?.let { return it.groupValues[1] }
        if ("电子版" in clause && "作业" in clause && "发到" in clause) return "提交电子版作业"
        val clean = subject.trim().trim('《', '》', '「', '」')
        if (clean.length in 2..32 && (classSubject.containsMatchIn(clean) || studySubject.containsMatchIn(clean) ||
                eventWords.matches(clean))) return clean
        return eventWords.find(clause)?.value ?: "校园通知"
    }
}
