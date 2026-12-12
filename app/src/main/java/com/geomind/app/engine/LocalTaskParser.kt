package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import java.util.Calendar

enum class ProposalAction {
    CREATE,
    UPDATE,
    DUPLICATE,
    STALE_SOURCE, // 旧消息/旧截图时间戳早于已确认新安排，阻止倒覆盖
    IGNORE
}

/**
 * 增量 Patch 提议模型（严格遵循 DESIGN.md v2.1）：
 * - UPDATE 时仅改动本次消息明确提及的字段，未提及字段为 null，保留原值
 * - 携带原文证据 evidenceQuote 与 timeUncertain 标记，交由用户确认
 */
data class TaskPatch(
    val title: String? = null,
    val detailAppend: String? = null,
    val detailReplace: String? = null,
    val category: TaskCategory? = null,
    val deadlineMillis: Long? = null,
    val placeKeyword: String? = null
)

data class ParsedProposalItem(
    val action: ProposalAction,
    val targetTask: TaskEntity? = null,
    val patch: TaskPatch,
    val timeUncertain: Boolean = false,
    val changeSummary: String? = null,
    val evidenceQuote: String,
    val sourceApp: String,
    val sourceTimestampMillis: Long?,
    val routeLayer: String = "L1_LOCAL",
    val maskedPreview: String = "",
    val sourceType: SourceType = SourceType.SHARE_OCR
)

/**
 * L1 纯本地离线解析引擎（0ms 响应、零流量、零 API 费用）
 * 覆盖：
 * 1. 快递取件码 / 换柜变更 / 超时收费预警
 * 2. 会员自动续费 / 账单防反薅提醒
 * 3. 典型校园调课、换教室、体测/面试换场地与相对时间解析（支持 Phase 1 纯离线验收与防旧消息覆盖验证）
 */
class LocalTaskParser(
    private val masker: PrivacyMasker = PrivacyMasker()
) {

    fun parse(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>
    ): List<ParsedProposalItem> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val maskedBundle = masker.buildMaskedBundle(trimmed, activeTasks)
        val proposals = mutableListOf<ParsedProposalItem>()

        // 支持一段群消息按分号/换行拆分为多个子句，独立判定每条 item 的 action（修复单 action 缺陷）
        val clauses = trimmed.split(Regex("""[；;\n]+"""))
            .map { it.trim() }
            .filter { it.length >= 4 }

        for (clause in clauses) {
            val item = parseSingleClause(
                clause = clause,
                sourceApp = sourceApp,
                messageTimestampMillis = messageTimestampMillis,
                activeTasks = activeTasks,
                knownPlaces = knownPlaces,
                maskedPreview = maskedBundle.session.maskText(clause)
            )
            if (item != null) {
                proposals.add(item)
            }
        }
        return proposals
    }

    private fun parseSingleClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String
    ): ParsedProposalItem? {
        // 规则 1：快递取件 / 换柜 / 超时收费预警
        if (DELIVERY_HINT.containsMatchIn(clause)) {
            return parseDeliveryClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview)
        }

        // 规则 2：会员自动续费 / 账单防反薅
        if (BILL_HINT.containsMatchIn(clause)) {
            return parseBillClause(clause, sourceApp, messageTimestampMillis, maskedPreview)
        }

        // 规则 3：校园调课 / 换教室 / 体测面试换场地 / 作业延期与补充要求
        if (CAMPUS_EVENT_HINT.containsMatchIn(clause)) {
            return parseCampusEventClause(clause, sourceApp, messageTimestampMillis, activeTasks, knownPlaces, maskedPreview)
        }

        return null
    }

    private fun parseDeliveryClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String
    ): ParsedProposalItem {
        val code = PICKUP_CODE_EXTRACT.find(clause)?.groupValues?.getOrNull(2)
        val placeMatch = matchKnownPlace(clause, knownPlaces) ?: extractRawPlace(clause) ?: "菜鸟驿站"
        val isOverdueWarning = clause.contains("收费") || clause.contains("滞留") || clause.contains("超时")
        val isCabinetMoved = clause.contains("转放") || clause.contains("改放") || clause.contains("转至") || clause.contains("更新")

        // 查找已存在的快递事项进行去重或换柜更新
        val existing = activeTasks.firstOrNull { task ->
            task.category == TaskCategory.DELIVERY && (
                (code != null && task.detail.contains(code)) ||
                (isCabinetMoved || isOverdueWarning) && task.placeKeyword?.let { clause.contains(it) || it.contains("驿站") || it.contains("丰巢") } == true
            )
        }

        if (existing != null) {
            if (messageTimestampMillis != null && messageTimestampMillis < existing.sourceTimestampMillis) {
                return ParsedProposalItem(
                    action = ProposalAction.STALE_SOURCE,
                    targetTask = existing,
                    patch = TaskPatch(),
                    changeSummary = "该通知时间早于已确认版本，已阻止旧消息覆盖",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            if (code != null && existing.detail.contains(code) && !isOverdueWarning && !isCabinetMoved) {
                return ParsedProposalItem(
                    action = ProposalAction.DUPLICATE,
                    targetTask = existing,
                    patch = TaskPatch(),
                    changeSummary = "取件码 $code 已在清单中，自动合并去重",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            val detailReplace = if (code != null && !existing.detail.contains(code)) "取件码：$code" else null
            val detailAppend = if (isOverdueWarning) "滞留/超时收费预警" else null

            val newPlace = if (placeMatch != existing.placeKeyword) placeMatch else null
            val summary = buildList {
                if (newPlace != null) add("地点：${existing.placeKeyword ?: "原地点"} → $newPlace")
                if (detailReplace != null) add("替换新取件码：$code")
                if (detailAppend != null) add(detailAppend)
            }.joinToString("；").ifBlank { "快递状态更新" }

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = existing,
                patch = TaskPatch(
                    detailAppend = detailAppend,
                    detailReplace = detailReplace,
                    placeKeyword = newPlace
                ),
                changeSummary = summary,
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        val parsedDeadline = messageTimestampMillis?.let { parseRelativeTime(clause, it) }
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = "${placeMatch}取快递",
                detailAppend = buildString {
                    if (code != null) append("取件码：$code")
                    if (isOverdueWarning) append("（超时收费预警）")
                }.ifBlank { "收到新快递通知" },
                category = TaskCategory.DELIVERY,
                deadlineMillis = parsedDeadline,
                placeKeyword = placeMatch
            ),
            timeUncertain = messageTimestampMillis == null,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun parseBillClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        maskedPreview: String
    ): ParsedProposalItem {
        val amount = Regex("""(\d+(?:\.\d{1,2})?\s*元)""").find(clause)?.value
        val explicitDeadline = messageTimestampMillis?.let { parseRelativeTime(clause, it) }
        val deadline = explicitDeadline ?: messageTimestampMillis?.let { it + 24L * 3600_000L }
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = "会员自动续费防反薅预警",
                detailAppend = listOfNotNull(
                    amount?.let { "预计扣费：$it" },
                    "请核对是否需要提前关闭自动续费"
                ).joinToString(" · "),
                category = TaskCategory.BILL,
                deadlineMillis = deadline
            ),
            timeUncertain = explicitDeadline == null,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun parseCampusEventClause(
        clause: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>,
        maskedPreview: String
    ): ParsedProposalItem {
        val isChangeIntent = CHANGE_WORDS.containsMatchIn(clause)
        val parsedPlace = extractTargetPlaceAfterChange(clause)
            ?: matchKnownPlace(clause, knownPlaces)
            ?: extractRawPlace(clause)
        val parsedDeadline = messageTimestampMillis?.let { parseRelativeTime(clause, it) }
        val carryNote = extractCarryItem(clause)

        // 尝试匹配已有未完成事项（如“大物实验”“体测”“高数作业”“班会”）
        val matchedExisting = activeTasks.singleOrNull { task ->
            val coreKeywords = listOf("大物实验", "物理实验", "实验课", "体测", "高数", "英语课", "班会", "宣讲会", "面试", "答辩", "报告", "作业")
            coreKeywords.any { kw -> task.title.contains(kw) && clause.contains(kw) }
        }

        if (matchedExisting != null) {
            // 守卫：防旧截图/旧通知倒覆盖已确认的新安排（仅当新消息有可信时间戳时触发单调比较）
            if (messageTimestampMillis != null && messageTimestampMillis < matchedExisting.sourceTimestampMillis) {
                return ParsedProposalItem(
                    action = ProposalAction.STALE_SOURCE,
                    targetTask = matchedExisting,
                    patch = TaskPatch(),
                    changeSummary = "检测到旧时间戳消息（早于当前已确认版本），已自动拦截防止倒覆盖",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }

            // 增量 Patch：仅填写本句明确改动的字段，未提及字段保持 null
            val newPlace = if (parsedPlace != null && parsedPlace != matchedExisting.placeKeyword) parsedPlace else null
            val newDeadline = if (parsedDeadline != null && parsedDeadline != matchedExisting.deadlineMillis) parsedDeadline else null
            val newDetail = if (carryNote != null && !matchedExisting.detail.contains(carryNote)) carryNote else null

            if (newPlace == null && newDeadline == null && newDetail == null) {
                return ParsedProposalItem(
                    action = ProposalAction.DUPLICATE,
                    targetTask = matchedExisting,
                    patch = TaskPatch(),
                    timeUncertain = messageTimestampMillis == null && hasTimeHint(clause),
                    changeSummary = if (messageTimestampMillis == null && hasTimeHint(clause)) {
                        "发送时间未知，请核对原文后手动调整事项时间"
                    } else "内容与当前已确认事项一致，无需重复创建",
                    evidenceQuote = clause,
                    sourceApp = sourceApp,
                    sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }

            val summaryParts = mutableListOf<String>()
            if (newPlace != null) summaryParts.add("地点：${matchedExisting.placeKeyword ?: "未指定"} → $newPlace")
            if (newDeadline != null) summaryParts.add("时间已更新（确认后将自动撤销旧闹钟）")
            if (newDetail != null) summaryParts.add("新增要求：$newDetail")

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = matchedExisting,
                patch = TaskPatch(
                    deadlineMillis = newDeadline,
                    placeKeyword = newPlace,
                    detailAppend = newDetail
                ),
                timeUncertain = parsedDeadline == null && hasTimeHint(clause),
                changeSummary = summaryParts.joinToString("；"),
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        // 未命中旧事项 -> 创建新事项
        val category = when {
            clause.contains("作业") || clause.contains("报告") -> TaskCategory.STUDY
            clause.contains("教室") || clause.contains("实验") || clause.contains("调课") -> TaskCategory.CLASS_VENUE
            else -> TaskCategory.LIFE
        }
        val title = inferEventTitle(clause, parsedPlace)
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = title,
                detailAppend = carryNote ?: if (isChangeIntent) "请核对最新变动细节" else "",
                category = category,
                deadlineMillis = parsedDeadline,
                placeKeyword = parsedPlace
            ),
            timeUncertain = parsedDeadline == null,
            evidenceQuote = clause,
            sourceApp = sourceApp,
            sourceTimestampMillis = messageTimestampMillis,
            maskedPreview = maskedPreview
        )
    }

    private fun extractTargetPlaceAfterChange(clause: String): String? {
        val target = PLACE_CHANGE.find(clause)?.groupValues?.get(1)?.trimStart() ?: return null
        if (TIME_PREFIX.containsMatchIn(target) || CLOCK.find(target)?.range?.first == 0) return null
        return PLACE_TOKEN.find(target)?.value?.trimEnd('上', '下', '中', '里', '的')
    }

    private fun hasTimeHint(clause: String): Boolean =
        CLOCK.containsMatchIn(clause) || TIME_PREFIX.containsMatchIn(clause.substringAfter("到"))

    private fun matchKnownPlace(clause: String, places: List<PlaceEntity>): String? {
        for (p in places) {
            if (clause.contains(p.name)) return p.name
            val aliases = p.aliases.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
            if (aliases.any { clause.contains(it) }) return p.name
        }
        return null
    }

    private fun extractRawPlace(clause: String): String? {
        return Regex("""(实验楼[A-Z0-9]*|\d+号楼丰巢柜|丰巢柜|东区菜鸟驿站|西区菜鸟驿站|菜鸟驿站|[一二三四五六]教\d*|图书馆|体育馆|南区操场|打印店)""")
            .find(clause)?.value
    }

    private fun extractCarryItem(clause: String): String? {
        val m = Regex("""(?:记得带|必带|携带|需带|交一份|提交)\s*([A-Za-z0-9\u4e00-\u9fa5、和]{2,14})""").find(clause)
        return m?.groupValues?.getOrNull(1)?.let { "必带/要求：$it" }
    }

    private fun inferEventTitle(clause: String, place: String?): String {
        val candidates = listOf("大物实验课", "物理实验", "体测补测", "体测", "高数作业", "实验报告", "班会", "宣讲会", "面试", "答辩")
        val hit = candidates.firstOrNull { clause.contains(it) }
        return when {
            hit != null && place != null -> "$hit（$place）"
            hit != null -> hit
            else -> clause.take(14)
        }
    }

    /**
     * 相对时间解析：严格以原消息时间戳 messageTimestampMillis 为基准，
     * 仅在明确出现具体时刻（如 14:30、下午4点、晚10点）时生成时间戳；
     * 若只说“明天上午”无具体钟点，则返回 null，交由本地保留旧时间或请用户核对。
     */
    private fun parseRelativeTime(clause: String, baseMillis: Long): Long? {
        val hourMatch = CLOCK.find(clause) ?: return null
        val (period, rawHour, colonMinutes, pointMinutes) = hourMatch.destructured
        var hour = parseClockNumber(rawHour) ?: return null
        val rawMinutes = colonMinutes.ifEmpty { pointMinutes }
        val minute = when (rawMinutes) {
            "" -> 0
            "半" -> 30
            else -> parseClockNumber(rawMinutes) ?: return null
        }

        if ((period == "下午" || period == "晚上" || period == "晚") && hour in 1..11) {
            hour += 12
        }
        if (hour !in 0..23 || minute !in 0..59) return null

        val cal = Calendar.getInstance().apply { timeInMillis = baseMillis }
        when {
            clause.contains("后天") -> cal.add(Calendar.DAY_OF_YEAR, 2)
            clause.contains("明天") || clause.contains("明晚") || clause.contains("明早") -> cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun parseClockNumber(value: String): Int? {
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

    companion object {
        private val DELIVERY_HINT = Regex("""取件码|菜鸟|丰巢|驿站|快递|包裹|滞留""")
        private val BILL_HINT = Regex("""自动续费|连续包月|即将扣费|会员到期|账单提醒""")
        private val CAMPUS_EVENT_HINT = Regex("""实验|教室|调课|体测|面试|答辩|班会|宣讲会|作业|报告|图书馆|打印""")
        private val CHANGE_WORDS = Regex("""改到|调到|改为|换到|延期|宽限|顺延|取消|转放|改放|新增|补交""")
        private val PLACE_CHANGE = Regex("""(?:改到|调到|改为|换到|移至|改至|放至|放到)(.+)""")
        private val PLACE_TOKEN = Regex("""^[A-Za-z0-9\u4e00-\u9fa5]{2,12}""")
        private val TIME_PREFIX = Regex("""^(?:今天|明天|明早|明晚|后天|今晚|上午|下午|早上|中午|晚上|凌晨|下?周[一二三四五六日天]|星期[一二三四五六日天]|\d{1,2}[月日号]|\d{4}[-/年])""")
        private const val CLOCK_NUMBER = """(?:\d{1,2}|[零〇一二两三四五六七八九十]{1,3})"""
        private val CLOCK = Regex(
            """(?<![A-Za-z0-9])(?:(上午|早上|中午|下午|晚上|晚))?\s*($CLOCK_NUMBER)\s*(?:[:：]\s*($CLOCK_NUMBER)|[点时]\s*(半|$CLOCK_NUMBER(?=分|[^\d一二三四五六七八九十]|$))?\s*分?)"""
        )
        private val PICKUP_CODE_EXTRACT = Regex("""(取件码[为是：:\s]*|凭\s*)([A-Za-z0-9]{1,3}-[A-Za-z0-9]{1,3}-[A-Za-z0-9]{2,5}|\d{6,8})""")
    }
}
