package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.CancelledSessionRestore
import com.geomind.app.engine.isRestorationNotice
import com.geomind.app.engine.isVerifiedRestoration
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.completionConflict
import com.geomind.app.engine.liveChoices
import com.geomind.app.engine.PatchField
import com.geomind.app.engine.TaskPatch
import com.geomind.app.engine.keepingOriginal
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.reviewSummary
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandRed

@Composable
internal fun ProposalDiffConfirmDialog(
    active: List<TaskEntity>,
    proposal: ParsedProposalItem,
    places: List<PlaceEntity>,
    remainingCount: Int,
    saving: Boolean,
    formatTime: (Long?) -> String,
    onSelect: (TaskEntity) -> Unit,
    onSelectDeadline: (Long) -> Unit,
    onCreateDelivery: () -> Unit,
    onStartNew: (String) -> Unit,
    onCorrectOcr: (String?, String?) -> Boolean,
    onConfirm: (Long?, Boolean, Long?, Set<PatchField>) -> Unit,
    onDismiss: () -> Unit
) {
    // CREATE 默认不设闹钟；UPDATE 默认沿用原事项闹钟状态（原无则无）
    val reviewDate = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA) }
    fun date(millis: Long?) = millis?.let { reviewDate.format(java.util.Date(it)) } ?: "未设"
    val reviewKey = "${proposal.operationId}/${proposal.action}/${proposal.targetTask?.id}/${proposal.targetTask?.version}"
    var keepTime by rememberSaveable(reviewKey) { mutableStateOf(false) }
    var keepPlace by rememberSaveable(reviewKey, proposal.patch.placeKeyword) { mutableStateOf(false) }
    val kept = buildSet {
        if (keepTime) add(PatchField.DEADLINE)
        if (keepPlace) add(PatchField.PLACE)
    }
    val reviewed = proposal.keepingOriginal(kept)
    val target = proposal.targetTask
    val importedFragment = proposal.routeLayer == com.geomind.app.engine.IMPORT_COMPLETION
    val supplement = proposal.routeLayer == ConversationCompletion.LAYER || importedFragment
    val conflict = proposal.completionConflict
    val warning = conflict || proposal.action == ProposalAction.STALE_SOURCE ||
        listOf("冲突", "不符").any { it in proposal.changeSummary.orEmpty() }
    val defaultReminder = remember(reviewed) {
        if (proposal.action == ProposalAction.UPDATE) proposal.targetTask?.let {
            TaskUpdateEngine.previewReminder(it, reviewed.patch, System.currentTimeMillis())
        } else null
    }
    var explicitReminder by rememberSaveable(reviewKey) { mutableStateOf<Long?>(null) }
    var hasExplicitChoice by rememberSaveable(reviewKey) { mutableStateOf(false) }
    val chosenRemindAtMillis = if (hasExplicitChoice) explicitReminder else defaultReminder
    var selectedPlaceId by rememberSaveable(reviewKey, proposal.patch.placeKeyword) { mutableStateOf<Long?>(null) }
    val placeChoices = if (proposal.action == ProposalAction.CREATE || proposal.action == ProposalAction.UPDATE) {
        TaskUpdateEngine.placeCandidates(reviewed.patch.placeKeyword, places)
    } else emptyList()
    val validPlaceId = selectedPlaceId?.takeIf { id -> placeChoices.any { it.id == id } }
    var showAlarmPicker by remember(proposal) { mutableStateOf(false) }
    var showDeadlinePicker by remember(proposal) { mutableStateOf(false) }

    val effectiveDeadline = when (proposal.action) {
        ProposalAction.CREATE -> reviewed.patch.deadlineMillis
        ProposalAction.UPDATE -> if (PatchField.DEADLINE in reviewed.patch.clear) null
            else reviewed.patch.deadlineMillis ?: target?.deadlineMillis
        else -> null
    }
    var allowLate by remember(reviewKey, effectiveDeadline, chosenRemindAtMillis) { mutableStateOf(false) }
    val keepAll = kept.isNotEmpty() && reviewed.patch == TaskPatch() && !hasExplicitChoice
    val choices = proposal.liveChoices(active)
    val badgeTitle = when (proposal.action) {
        ProposalAction.CREATE -> "✨ 发现新事项（共 $remainingCount 条待核对）"
        ProposalAction.UPDATE -> when {
            conflict -> "核对冲突信息"
            supplement -> "补充已有事项"
            else -> "核对事项变更"
        }
        ProposalAction.CANCEL -> "取消事项"
        ProposalAction.NEEDS_REVIEW -> when {
            proposal.isRestorationNotice -> "核对恢复通知"
            choices.candidates.isNotEmpty() -> "选择对应事项"
            else -> "请核对信息"
        }
        ProposalAction.DUPLICATE -> "这条信息已记录"
        ProposalAction.STALE_SOURCE -> "已保留较新的安排"
        ProposalAction.IGNORE -> "忽略"
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        icon = {
            Icon(
                imageVector = if (warning) Icons.Rounded.WarningAmber else Icons.Rounded.NotificationsActive,
                contentDescription = null,
                tint = if (warning) BrandRed else BrandBlue
            )
        },
        title = { Text(if (remainingCount > 1 && proposal.action != ProposalAction.CREATE)
            "$badgeTitle（共 $remainingCount 条待核对）" else badgeTitle, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(key(proposal) { rememberScrollState() }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (proposal.action == ProposalAction.UPDATE && proposal.targetTask != null) {
                    val old = proposal.targetTask
                    if (!old.isCompleted) {
                        val suggested = remember(proposal, validPlaceId, places) {
                            TaskUpdateEngine.applyProposalUpdate(
                                old, proposal, places, System.currentTimeMillis(),
                                selectedPlace = places.firstOrNull { it.id == validPlaceId }
                            ).updatedTask
                        }
                        ProposalComparisonCard(old, suggested, chosenRemindAtMillis, ::date, kept, saving) { field, keep ->
                            if (field == PatchField.PLACE) {
                                keepPlace = keep
                                selectedPlaceId = null
                            }
                            if (field == PatchField.DEADLINE && keepTime != keep) {
                                keepTime = keep
                                explicitReminder = null
                                hasExplicitChoice = false
                            }
                        }
                    } else Text("原事项已完成，不会再次修改。", color = BrandAmber)
                    if (!supplement && kept.isEmpty()) {
                        proposal.changeSummary?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    }
                    if (proposal.sourceTimestampMillis == null) {
                        Text("消息发送时间未知，请核对原文和时间。确认后保留原事项的来源时间。", fontSize = 11.sp, color = BrandAmber)
                    }
                    AlarmPickerControlRow(
                        remindAtMillis = chosenRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = {
                            explicitReminder = null
                            hasExplicitChoice = true
                        }
                    )
                } else if (proposal.action == ProposalAction.CREATE) {
                    Text("标题：${proposal.patch.title ?: "-"}", fontWeight = FontWeight.Bold)
                    Text("细节：${proposal.patch.detailAppend ?: "无"}", fontSize = 13.sp)
                    Text("地点：${proposal.patch.placeKeyword ?: "未指定"}", fontSize = 13.sp)
                    Text(
                        text = "截止/开始：${date(proposal.patch.deadlineMillis)}" +
                            if (proposal.timeUncertain) "（时间待核对）" else "",
                        fontSize = 13.sp,
                        color = if (proposal.timeUncertain) BrandAmber else Color(0xFF0F172A)
                    )
                    TextButton(enabled = !saving, onClick = { showDeadlinePicker = true }) { Text("修改时间") }
                    AlarmPickerControlRow(
                        remindAtMillis = chosenRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = {
                            explicitReminder = null
                            hasExplicitChoice = true
                        }
                    )
                } else {
                    val summary = when (proposal.action) {
                        ProposalAction.DUPLICATE -> "已有相同信息，保留原事项和提醒。"
                        ProposalAction.STALE_SOURCE -> "这条消息早于已确认的安排。"
                        else -> when {
                            !proposal.isRestorationNotice || proposal.isVerifiedRestoration -> proposal.reviewSummary
                            proposal.candidates.isEmpty() -> CancelledSessionRestore.MANUAL
                            else -> "请选择需要恢复的已取消场次"
                        }
                    }
                    Text(summary, fontSize = 13.sp, color = Color(0xFF334155))
                    if (proposal.action == ProposalAction.CANCEL) {
                        proposal.targetTask?.let { task ->
                            Text("将取消「${task.title}」· ${date(task.deadlineMillis)} · ${task.placeKeyword ?: "未设地点"}",
                                color = BrandRed, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (proposal.isRestorationNotice) {
                        proposal.candidates.forEach { candidate ->
                            FilterChip(selected = candidate.id == target?.id, enabled = !saving,
                                onClick = { onSelect(candidate) },
                                label = { Text("${candidate.title} · ${date(candidate.deadlineMillis)} · ${candidate.placeKeyword ?: "未设地点"}") })
                        }
                    }
                    if (proposal.isVerifiedRestoration && target != null) {
                        Text("恢复「${target.title}」 · ${date(target.deadlineMillis)} · ${target.placeKeyword ?: "未设地点"}")
                        TextButton(enabled = !saving, onClick = { showAlarmPicker = true }) {
                            Text(chosenRemindAtMillis?.let { "更改提醒 · " + date(it) } ?: "设置提醒（可选）")
                        }
                        if (chosenRemindAtMillis != null) {
                            TextButton(enabled = !saving, onClick = { explicitReminder = null; hasExplicitChoice = false }) {
                                Text("不设提醒")
                            }
                            if (chosenRemindAtMillis > (target.deadlineMillis ?: 0L)) Text("提醒不能晚于场次时间", color = BrandRed)
                        }
                    }
                    if (proposal.action == ProposalAction.NEEDS_REVIEW && !proposal.isRestorationNotice) {
                        ReviewCandidates(choices, active, saving, ::date, onSelect, onStartNew)
                        if (proposal.canChooseDeadline) {
                            proposal.patch.title?.let { Text("事项：$it", fontWeight = FontWeight.Bold) }
                            proposal.patch.placeKeyword?.let { Text("地点：$it", fontSize = 13.sp) }
                            proposal.patch.detailAppend?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 13.sp) }
                        }
                        if (proposal.canChooseDeadline && proposal.patch.deadlineMillis != null) {
                            TextButton(enabled = !saving, onClick = { showDeadlinePicker = true }) { Text("修改时间") }
                        }
                    }
                    if (proposal.canCreateDelivery) {
                        TextButton(enabled = !saving, onClick = onCreateDelivery) { Text("作为新快递建卡") }
                    }
                }
                LateReminderWarning(target, effectiveDeadline, chosenRemindAtMillis, allowLate, saving, formatTime,
                    { explicitReminder = it; hasExplicitChoice = true }, { allowLate = true })
                if (placeChoices.size > 1) {
                    Text("有多个同名地点，请选择具体地点。", color = BrandAmber)
                    placeChoices.forEach { place ->
                        FilterChip(selected = validPlaceId == place.id, enabled = !saving,
                            onClick = { selectedPlaceId = place.id }, label = { Text(placeChoiceLabel(place, placeChoices)) })
                    }
                }
                if (reviewed.patch.deadlineMillis?.let { it <= System.currentTimeMillis() } == true) {
                    Text("解析出的时间已过，请核对后再确认。", color = BrandRed)
                } else if (proposal.action == ProposalAction.UPDATE && proposal.timeUncertain) {
                    Text(if (proposal.patch.deadlineMillis == null && target?.deadlineMillis != null)
                        "时间待核对，默认沿用原事项时间。" else "时间不确定，请对照原文核对。", color = BrandAmber)
                }

                HorizontalDivider()
                if (proposal.action == ProposalAction.CREATE && proposal.sourceTimestampMillis == null) {
                    Text(if (proposal.changeSummary == "已核对日期和时间") {
                        "原消息发送时间未知；事项时间已确认。"
                    } else if (proposal.referenceTimestampMillis != null) "发送时间未知，日期按参考时间推算，请核对。"
                    else "原消息发送时间未知。", fontSize = 11.sp, color = BrandAmber)
                }
                if (proposal.sourceType == SourceType.SHARE_OCR) OcrCorrection(proposal, saving, onCorrectOcr)
                val source = if (importedFragment) "本地补全" else if (supplement) "同会话补充" else when (proposal.routeLayer) {
                    com.geomind.app.engine.ASSIST_LAYER -> "L1.5 · 本地小模型补充，请核实"
                    "L1.5_LOCAL+L2_TITLE" -> "L1.5 · 本地小模型，L2 优化标题"
                    "L1_LOCAL+L2_TITLE" -> "L1 · 本地规则，L2 优化标题"
                    "L1_LOCAL" -> "L1 · 本地规则"
                    "L2_DEEPSEEK" -> "L2 · DeepSeek"
                    else -> proposal.routeLayer
                }
                Text("来源：${proposal.sourceApp} · $source", fontSize = 11.sp, color = Color.Gray)
                val notificationBody = proposal.notificationBody
                if (proposal.sourceType == SourceType.NOTIFICATION) {
                    Text(if (notificationBody.isNullOrBlank()) "脱敏原文证据" else "通知正文", fontSize = 12.sp)
                    key(proposal.operationId) {
                        ExpandableNotificationBody(notificationBody?.takeIf(String::isNotBlank) ?: proposal.evidenceQuote)
                    }
                } else {
                    Text("原文证据：「${proposal.evidenceQuote}」", fontSize = 12.sp, color = Color(0xFF334155))
                }
                if (proposal.maskedPreview.isNotBlank()) {
                    key(proposal.operationId) {
                        var showPreview by remember(proposal.maskedPreview) { mutableStateOf(false) }
                        TextButton(onClick = { showPreview = !showPreview }) {
                            Text(if (showPreview) "收起隐私脱敏预览" else "查看隐私脱敏预览")
                            RotatingChevron(showPreview)
                        }
                        if (showPreview) Text(proposal.maskedPreview, fontSize = 12.sp, color = BrandBlue)
                    }
                }
            }
        },
        confirmButton = {
            val inferred = proposal.patch.deadlineMillis?.takeIf { it > System.currentTimeMillis() && proposal.canChooseDeadline }
            if (proposal.isVerifiedRestoration) {
                Button(enabled = !saving && (chosenRemindAtMillis == null ||
                    chosenRemindAtMillis <= (target?.deadlineMillis ?: 0L)), onClick = {
                    onConfirm(chosenRemindAtMillis, hasExplicitChoice, null, emptySet())
                }) {
                    Text(if (saving) "正在恢复…" else "确认恢复原事项")
                }
            } else if (proposal.action == ProposalAction.NEEDS_REVIEW && !proposal.canChooseDeadline) {
                TextButton(enabled = !saving, onClick = onDismiss) { Text("暂不修改") }
            } else Button(enabled = !saving && (placeChoices.size <= 1 || validPlaceId != null) &&
                (keepAll || allowLate || !lateReminder(effectiveDeadline, chosenRemindAtMillis)), onClick = {
                when {
                    keepAll -> onDismiss()
                    inferred != null -> onSelectDeadline(inferred)
                    proposal.canChooseDeadline -> showDeadlinePicker = true
                    else -> onConfirm(chosenRemindAtMillis, hasExplicitChoice, validPlaceId, kept)
                }
            }) {
                Text(
                    if (saving) "正在保存…" else when (proposal.action) {
                        ProposalAction.UPDATE -> when {
                            keepAll -> "保留原安排"
                            importedFragment -> "确认补全到该事项"
                            supplement && !conflict -> "确认补充"
                            else -> "确认更新"
                        }
                        ProposalAction.CANCEL -> "确认取消并撤销提醒"
                        ProposalAction.NEEDS_REVIEW -> if (inferred != null) "按此时间继续" else "选择日期和时间"
                        ProposalAction.DUPLICATE -> "知道了，保留原事项"
                        ProposalAction.STALE_SOURCE -> "知道了（保留新安排）"
                        else -> if (chosenRemindAtMillis != null) "确认写入并设闹钟" else "确认写入清单"
                    }
                )
            }
        },
        dismissButton = {
            if ((proposal.action != ProposalAction.NEEDS_REVIEW || proposal.canChooseDeadline || proposal.isVerifiedRestoration) &&
                proposal.action != ProposalAction.DUPLICATE && proposal.action != ProposalAction.STALE_SOURCE && !keepAll) {
                TextButton(enabled = !saving, onClick = onDismiss) {
                    Text(if (proposal.action == ProposalAction.UPDATE) "放弃变更" else "忽略此条")
                }
            }
        }
    )

    if (showAlarmPicker) {
        DateTimeWheelPickerDialog(
            initialMillis = chosenRemindAtMillis,
            onDismiss = { showAlarmPicker = false },
            onConfirm = { millis ->
                explicitReminder = millis
                hasExplicitChoice = true
                showAlarmPicker = false
            }
        )
    }
    if (showDeadlinePicker) {
        DateTimeWheelPickerDialog(
            initialMillis = proposal.patch.deadlineMillis ?: proposal.targetTask?.deadlineMillis,
            title = "选择事项日期和时间",
            allowPast = true,
            onDismiss = { showDeadlinePicker = false },
            onConfirm = {
                showDeadlinePicker = false
                onSelectDeadline(it)
            }
        )
    }
}
