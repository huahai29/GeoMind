package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

enum class ProposalAction {
    CREATE,
    UPDATE,
    CANCEL,
    NEEDS_REVIEW,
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
    val sourceType: SourceType = SourceType.SHARE_OCR,
    val candidates: List<TaskEntity> = emptyList(),
    val notificationPackage: String? = null,
    val notificationTitle: String = ""
)

internal val ParsedProposalItem.canChooseDeadline: Boolean
    get() = action == ProposalAction.NEEDS_REVIEW && timeUncertain && (targetTask != null || patch.title != null)

internal fun ParsedProposalItem.withReviewedDeadline(deadline: Long): ParsedProposalItem {
    require(canChooseDeadline)
    return copy(
        action = if (targetTask == null) ProposalAction.CREATE else ProposalAction.UPDATE,
        patch = patch.copy(deadlineMillis = deadline),
        candidates = emptyList(),
        timeUncertain = false,
        changeSummary = "已核对日期和时间"
    )
}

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
                val past = item.patch.deadlineMillis?.let { it <= System.currentTimeMillis() } == true
                proposals.add(if (past) item.copy(timeUncertain = true) else item)
            }
        }
        return proposals.distinctProposals()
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
        if (CAMPUS_EVENT_HINT.containsMatchIn(clause) || MessageTime.change.containsMatchIn(clause)) {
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
        val code = PickupCodes.read(clause)
        val placeMatch = matchKnownPlace(clause, knownPlaces) ?: extractRawPlace(clause)
        val isOverdueWarning = clause.contains("收费") || clause.contains("滞留") || clause.contains("超时")
        val isCabinetMoved = clause.contains("转放") || clause.contains("改放") || clause.contains("转至") || clause.contains("更新")

        val packages = activeTasks.filter { it.category == TaskCategory.DELIVERY && !it.isCompleted }
        val candidates = if (code != null) packages.filter { PickupCodes.read(it.detail) == code }
            else if (isCabinetMoved || isOverdueWarning) packages else emptyList()
        if (candidates.size > 1 || (candidates.isEmpty() && (isOverdueWarning || isCabinetMoved))) {
            return ParsedProposalItem(
                ProposalAction.NEEDS_REVIEW, patch = TaskPatch(), candidates = candidates,
                changeSummary = if (candidates.isEmpty()) "无法匹配包裹，请核对取件码" else "请选择对应的包裹",
                evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }
        val existing = candidates.singleOrNull()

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
            if (code != null && !isOverdueWarning && !isCabinetMoved) {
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
            val detailAppend = if (isOverdueWarning) "滞留/超时收费预警" else null

            val newPlace = if (isCabinetMoved && placeMatch != existing.placeKeyword) placeMatch else null
            val summary = buildList {
                if (newPlace != null) add("地点：${existing.placeKeyword ?: "原地点"} → $newPlace")
                if (detailAppend != null) add(detailAppend)
            }.joinToString("；").ifBlank { "快递状态更新" }

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = existing,
                patch = TaskPatch(
                    detailAppend = detailAppend,
                    placeKeyword = newPlace
                ),
                changeSummary = summary,
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        val parsedDeadline = MessageTime.parse(clause, messageTimestampMillis)
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = "${placeMatch.orEmpty()}取快递",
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
        val explicitDeadline = MessageTime.parse(clause, messageTimestampMillis)
        val chargeDate = if (MessageTime.hinted(clause)) MessageTime.date(clause, messageTimestampMillis) else null
        return ParsedProposalItem(
            action = ProposalAction.CREATE,
            patch = TaskPatch(
                title = "会员自动续费防反薅预警",
                detailAppend = listOfNotNull(
                    chargeDate?.let { "扣费日期：$it" },
                    amount?.let { "预计扣费：$it" },
                    "请核对是否需要提前关闭自动续费"
                ).joinToString(" · "),
                category = TaskCategory.BILL,
                deadlineMillis = explicitDeadline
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
        maskedPreview: String,
        selected: TaskEntity? = null
    ): ParsedProposalItem {
        val isChangeIntent = CHANGE_WORDS.containsMatchIn(clause) || MessageTime.change.containsMatchIn(clause)
        val target = MessageTime.target(clause)
        val parsedPlace = matchKnownPlace(target, knownPlaces) ?: extractRawPlace(target)
            ?: extractTargetPlaceAfterChange(clause)
        val parsedDeadline = MessageTime.parse(clause, messageTimestampMillis)
        val carryNote = extractCarryItem(clause)
        val category = when {
            clause.contains("作业") || clause.contains("报告") -> TaskCategory.STUDY
            clause.contains("教室") || clause.contains("实验") || clause.contains("调课") -> TaskCategory.CLASS_VENUE
            else -> TaskCategory.LIFE
        }
        val cancellation = campusCancellation(clause)
        val subjectText = (cancellation?.subjectText ?: MessageTime.beforeChange(clause) ?: clause)
            .substringBefore("仍在").substringBefore("将在").substringBefore("在上课")
        val rawSubject = MessageTime.eventSubject(subjectText)
        val subject = normalizedEventName(rawSubject)
        val title = if (subject.length >= 2 && MessageTime.beforeChange(clause) != null) rawSubject
            else inferEventTitle(clause, parsedPlace)
        val possible = activeTasks.filter { task ->
            !task.isCompleted && task.category != TaskCategory.BILL && task.category != TaskCategory.DELIVERY &&
                (taskEventName(task, knownPlaces) == subject ||
                    EVENTS.any { it in task.title && it in subjectText } || task.title in subjectText)
        }
        val exact = possible.filter { subject.length >= 2 && subject !in GENERIC && taskEventName(it, knownPlaces) == subject }
        val oldTime = MessageTime.beforeChange(clause)?.let { MessageTime.parse(it, messageTimestampMillis) }
        val matchedExisting = selected ?: exact.singleOrNull() ?: oldTime?.let { old ->
            exact.singleOrNull { it.deadlineMillis == old }
        }

        fun review(
            message: String,
            candidates: List<TaskEntity> = emptyList(),
            checkTime: Boolean = false,
            patch: TaskPatch = TaskPatch()
        ) =
            ParsedProposalItem(
                ProposalAction.NEEDS_REVIEW, targetTask = matchedExisting, patch = patch,
                candidates = candidates, timeUncertain = checkTime, changeSummary = message,
                evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )

        val wholeCancellation = cancellation?.wholeTask == true && subject.length >= 2 && subject !in GENERIC
        val requirementChange = cancellation?.detail
        if (cancellation != null && !wholeCancellation && requirementChange == null) {
            return review("请核对取消范围和原安排，确认后可在清单手动修改")
        }
        if (matchedExisting == null && (cancellation != null || possible.isNotEmpty())) {
            val candidates = exact.ifEmpty { possible }
            return review(
                if (candidates.isEmpty()) "已识别取消通知，清单中未找到对应事项" else "请选择对应事项，若均不匹配请忽略",
                candidates
            )
        }

        if (MessageTime.hinted(target) && parsedDeadline == null && cancellation == null) {
            val patch = if (matchedExisting == null) {
                TaskPatch(title = title, category = category, placeKeyword = parsedPlace, detailAppend = carryNote)
            } else {
                TaskPatch(
                    placeKeyword = parsedPlace?.takeUnless { it == matchedExisting.placeKeyword },
                    detailAppend = carryNote?.takeUnless { it in matchedExisting.detail }
                )
            }
            return review("无法确定通知中的具体时间，请对照原文选择日期和时间", checkTime = true, patch = patch)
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
            val newPlace = parsedPlace?.takeIf { cancellation == null && it != matchedExisting.placeKeyword }
            val newDeadline = parsedDeadline?.takeIf { cancellation == null && it != matchedExisting.deadlineMillis }
            val newDetail = (requirementChange ?: carryNote)?.takeUnless { it in matchedExisting.detail }

            if (wholeCancellation) {
                return ParsedProposalItem(
                    action = ProposalAction.CANCEL, targetTask = matchedExisting, patch = TaskPatch(),
                    changeSummary = "确认取消「${matchedExisting.title}」并撤销提醒",
                    evidenceQuote = clause, sourceApp = sourceApp, sourceTimestampMillis = messageTimestampMillis,
                    maskedPreview = maskedPreview
                )
            }
            if (isChangeIntent && cancellation == null && parsedDeadline == null && newPlace == null && newDetail == null) {
                return review("无法确定新的安排，请核对原文后手动修改")
            }
            if (newPlace == null && newDeadline == null && newDetail == null) {
                return ParsedProposalItem(
                    action = ProposalAction.DUPLICATE,
                    targetTask = matchedExisting,
                    patch = TaskPatch(),
                    timeUncertain = messageTimestampMillis == null && MessageTime.hinted(clause),
                    changeSummary = if (messageTimestampMillis == null && MessageTime.hinted(clause)) {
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
            if (newDetail != null) summaryParts.add(if (requirementChange != null) newDetail else "新增要求：$newDetail")

            return ParsedProposalItem(
                action = ProposalAction.UPDATE,
                targetTask = matchedExisting,
                patch = TaskPatch(
                    deadlineMillis = newDeadline,
                    placeKeyword = newPlace,
                    detailAppend = newDetail
                ),
                timeUncertain = cancellation == null && parsedDeadline == null && MessageTime.hinted(target),
                changeSummary = summaryParts.joinToString("；"),
                evidenceQuote = clause,
                sourceApp = sourceApp,
                sourceTimestampMillis = messageTimestampMillis,
                maskedPreview = maskedPreview
            )
        }

        // 未命中旧事项 -> 创建新事项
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

    private data class CampusCancellation(val subjectText: String, val wholeTask: Boolean, val detail: String? = null)

    private fun campusCancellation(clause: String): CampusCancellation? {
        if (!CANCELLATION_MENTION.containsMatchIn(clause)) return null
        val cancellation = CANCELLATION.find(clause) ?: return CampusCancellation(clause, false)
        val before = clause.substring(0, cancellation.range.first).trim()
        val after = clause.substring(cancellation.range.last + 1).trim()
        val subject = before.ifEmpty { after }
        val detail = if (before.isNotEmpty() && cancellation.value == "取消") {
            when {
                SIGN_IN_REQUIREMENT.containsMatchIn(after) -> "最新要求：无需签到"
                else -> MATERIAL_REQUIREMENT.find(after)?.groupValues?.get(1)?.removeSuffix("要求")
                    ?.let { "最新要求：无需$it" }
            }
        } else null
        val wholeTask = !CANCEL_SCOPE.containsMatchIn(subject) && if (before.isEmpty()) {
            normalizedEventName(after) == normalizedEventName(MessageTime.eventSubject(after))
        } else PLAIN_CANCELLATION_END.matches(after)
        return CampusCancellation(subject, wholeTask, detail)
    }

    private fun normalizedEventName(value: String): String =
        value.trim().trim('《', '》', '「', '」', '。', '！', '!').removeSuffix("课")

    private fun taskEventName(task: TaskEntity, knownPlaces: List<PlaceEntity>): String {
        // 旧版曾把地点追加到标题，换地点后旧后缀可能仍留在标题里。
        val suffix = TITLE_SUFFIX.find(task.title)
        val place = suffix?.groupValues?.get(1)
        val name = if (suffix != null && place != null &&
            (place == task.placeKeyword || extractRawPlace(place) == place || knownPlaces.any { it.name == place })
        ) task.title.substring(0, suffix.range.first) else task.title
        return normalizedEventName(name)
    }

    private fun extractTargetPlaceAfterChange(clause: String): String? {
        val target = PLACE_CHANGE.find(clause)?.groupValues?.get(1)?.trimStart() ?: return null
        if (MessageTime.hinted(target)) return null
        return PLACE_TOKEN.find(target)?.value?.trimEnd('上', '下', '中', '里', '的')
    }

    fun selectCandidate(item: ParsedProposalItem, task: TaskEntity, places: List<PlaceEntity>): ParsedProposalItem {
        require(task in item.candidates)
        val result = if (task.category == TaskCategory.DELIVERY) {
            parseDeliveryClause(item.evidenceQuote, item.sourceApp, item.sourceTimestampMillis, listOf(task), places, item.maskedPreview)
        } else {
            parseCampusEventClause(item.evidenceQuote, item.sourceApp, item.sourceTimestampMillis, listOf(task), places, item.maskedPreview, task)
        }
        return result.copy(
            sourceType = item.sourceType,
            notificationPackage = item.notificationPackage,
            notificationTitle = item.notificationTitle
        )
    }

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

    companion object {
        private val DELIVERY_HINT = Regex("""取件码|菜鸟|丰巢|驿站|快递|包裹|滞留""")
        private val BILL_HINT = Regex("""自动续费|连续包月|即将扣费|会员到期|账单提醒""")
        private val CAMPUS_EVENT_HINT = Regex("""取消|课|实验|教室|体测|面试|答辩|班会|宣讲会|作业|报告|图书馆|打印""")
        private val CHANGE_WORDS = Regex("""改到|调到|改为|换到|延期|宽限|顺延|取消|转放|改放|新增|补交""")
        private val PLACE_CHANGE = Regex("""(?:改到|调到|改为|换到|移至|改至|放至|放到)(.+)""")
        private val PLACE_TOKEN = Regex("""^[A-Za-z0-9\u4e00-\u9fa5]{2,12}""")
        private val TITLE_SUFFIX = Regex("""[（(]([^()（）]+)[）)]$""")
        private val CANCELLATION_MENTION = Regex("""取消|停课""")
        private val CANCELLATION = Regex("""(?<!不)(?<!未)(?<!没有)(?:取消|停课)""")
        private val PLAIN_CANCELLATION_END = Regex("""(?:了|通知)?[。！!]*""")
        private val SIGN_IN_REQUIREMENT = Regex("""^签到(?:的?要求)?(?=$|[\s，,。！!])""")
        private val MATERIAL_REQUIREMENT = Regex("""^((?:携带|提交|上交)[\p{L}\p{N}、]{2,24})(?=$|[\s，,。！!])""")
        private val CANCEL_SCOPE = Regex("""签到|携带|提交|上交|延期|延后|推迟|顺延|要求""")
        private val GENERIC = setOf("作业", "报告", "实验", "面试", "课程", "答辩", "宣讲会")
        private val EVENTS = GENERIC + setOf("班会", "体测")
    }
}
