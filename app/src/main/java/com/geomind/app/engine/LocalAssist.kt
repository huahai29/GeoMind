package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.diagnostics.Scrubber
import com.geomind.app.diagnostics.Step
import kotlin.math.roundToInt

internal const val ASSIST_LAYER = "L1.5_LOCAL"
private val skipIntent = Regex("无需|不必|不用|不要|请勿|已经|已完成|已提交|已交|已还|已办理|已领取|已取件|已结束|已报名|已缴费|缴费成功|充值成功|已缴|成功支付|已支付|已充值|已结清|是否|如果|假如|可能|取消|恢复|改期|延期|推迟|另行通知|验证码|密码|取件码|[？?]")

internal fun assistedItems(
    model: PortableIntentClassifier, text: String, source: String, sent: Long?, reference: Long?,
    local: List<ParsedProposalItem>, tasks: List<TaskEntity>, places: List<PlaceEntity>,
    probe: ((Step, Int) -> Unit)?
): List<ParsedProposalItem> {
    if (text.length > LocalIntentPasteExperiment.MAX_INPUT_LENGTH || Scrubber.containsCredential(text)) {
        probe?.invoke(if (text.length > LocalIntentPasteExperiment.MAX_INPUT_LENGTH) Step.AB_TOO_LONG else Step.AB_SKIPPED, 1)
        return emptyList()
    }
    val covered = local.map { ChangeIntent.canonical(it.evidenceQuote) }.filter { it.isNotEmpty() }
    val seen = mutableSetOf<String>()
    val masker = PrivacyMasker.MaskSession()
    val items = mutableListOf<ParsedProposalItem>()
    probe?.invoke(Step.AB_THRESHOLD_PPM, (model.threshold * 1_000_000).roundToInt())
    for (part in CampusNotice.scopedClauses(text)) {
        val line = part.evidence.trim()
        val key = ChangeIntent.canonical(line)
        if (key.isBlank() || !seen.add(key) || covered.any { key in it || it in key } ||
            part.question || IntentSummary.irrelevant(line) || ChangeIntent.matches(line) || ChangeIntent.chat(line) ||
            skipIntent.containsMatchIn(line) || CampusAgenda.notActionable(line)) continue
        val score = model.score(line) ?: continue
        probe?.invoke(Step.AB_SCORED, 1)
        probe?.invoke(Step.ASSIST_SCORE, (score.value * 1_000_000).roundToInt())
        if (!score.isCandidate) continue
        val place = CampusNotice.place(line, places)
        val masked = masker.maskText(line)
        val titleText = CampusNotice.cleanEnvelope(masked)
        val title = CampusActionTitle.concise(titleText, place.name)
            ?: CampusNotice.deliverableTitle(titleText)
            ?: IntentSummary.title(titleText)

        val whenText = IntentSummary.timeText(if (MessageTime.hasDateHint(line)) line else part.dateContext.orEmpty() + line)
        val due = if (MessageTime.hasClock(whenText) && !MessageTime.ambiguousClock(whenText))
            MessageTime.parse(whenText, reference) else null
        if (tasks.any { !it.isCompleted && it.title == title && it.sourceQuote == line && it.deadlineMillis == due }) continue
        val amount = IntentSummary.amount(line)
        val details = listOfNotNull(
            if (due == null) IntentSummary.partial(whenText, reference) else null,
            amount,
            if ("群文件" in line) "提交至群文件" else null,
            Scrubber.clean(masked).take(180).takeUnless { it == title }
        ).joinToString(" · ").ifBlank { null }
        items += ParsedProposalItem(ProposalAction.CREATE,
            patch = TaskPatch(title = title, detailAppend = details, deadlineMillis = due,
                category = if (amount != null && "电费" in title) TaskCategory.BILL else TaskCategory.LIFE,
                placeKeyword = place.name.takeUnless { place.uncertain }),
            timeUncertain = due == null && MessageTime.hinted(whenText),
            evidenceQuote = line, maskedPreview = Scrubber.clean(masked), sourceApp = source,
            sourceTimestampMillis = sent, referenceTimestampMillis = reference, routeLayer = ASSIST_LAYER)
    }
    probe?.invoke(Step.AB_HINTS, items.size)
    return items
}
