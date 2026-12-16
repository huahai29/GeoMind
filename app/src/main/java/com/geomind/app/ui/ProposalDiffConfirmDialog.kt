package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.reviewSummary
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import com.geomind.app.ui.theme.BrandRed
import com.geomind.app.ui.theme.BrandRedSoft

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
    onConfirm: (Long?, Boolean, Long?) -> Unit,
    onDismiss: () -> Unit
) {
    // CREATE 默认不设闹钟；UPDATE 默认沿用原事项闹钟状态（原无则无）
    val reviewDate = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA) }
    fun date(millis: Long?) = millis?.let { reviewDate.format(java.util.Date(it)) } ?: "未设"
    val defaultReminder = remember(proposal) {
        if (proposal.action == ProposalAction.UPDATE) proposal.targetTask?.let {
            TaskUpdateEngine.previewReminder(it, proposal.patch, System.currentTimeMillis())
        } else null
    }
    var explicitReminder by remember(proposal) { mutableStateOf<Long?>(null) }
    var hasExplicitChoice by remember(proposal) { mutableStateOf(false) }
    val chosenRemindAtMillis = if (hasExplicitChoice) explicitReminder else defaultReminder
    var selectedPlaceId by remember(proposal) { mutableStateOf<Long?>(null) }
    val placeChoices = if (proposal.action == ProposalAction.CREATE || proposal.action == ProposalAction.UPDATE) {
        TaskUpdateEngine.placeCandidates(proposal.patch.placeKeyword, places)
    } else emptyList()
    val validPlaceId = selectedPlaceId?.takeIf { id -> placeChoices.any { it.id == id } }
    var showAlarmPicker by remember(proposal) { mutableStateOf(false) }
    var showDeadlinePicker by remember(proposal) { mutableStateOf(false) }

    val badgeTitle = when (proposal.action) {
        ProposalAction.CREATE -> "✨ 发现新事项（共 $remainingCount 条待核对）"
        ProposalAction.UPDATE -> "🔄 检测到原事项变更（确认后自动撤旧闹钟）"
        ProposalAction.CANCEL -> "取消事项"
        ProposalAction.NEEDS_REVIEW -> "请人工核对"
        ProposalAction.DUPLICATE -> "♻ 跨来源重复通知（建议合并去重）"
        ProposalAction.STALE_SOURCE -> "🛡 拦截过时旧消息（防倒覆盖保护）"
        ProposalAction.IGNORE -> "忽略"
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        icon = {
            Icon(
                imageVector = if (proposal.action == ProposalAction.STALE_SOURCE) Icons.Rounded.WarningAmber else Icons.Rounded.NotificationsActive,
                contentDescription = null,
                tint = if (proposal.action == ProposalAction.STALE_SOURCE) BrandRed else BrandBlue
            )
        },
        title = { Text(badgeTitle, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (proposal.action == ProposalAction.UPDATE && proposal.targetTask != null) {
                    val old = proposal.targetTask
                    if (!old.isCompleted) {
                        val updated = remember(proposal, chosenRemindAtMillis, validPlaceId, places) {
                            TaskUpdateEngine.applyProposalUpdate(
                                old, proposal, places, System.currentTimeMillis(), chosenRemindAtMillis,
                                useOverrideRemindAt = true, selectedPlace = places.firstOrNull { it.id == validPlaceId }
                            ).updatedTask
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(old, updated).forEachIndexed { index, task ->
                                val prior = index == 0
                                Card(modifier = Modifier.weight(1f), colors = CardDefaults.cardColors(
                                    containerColor = if (prior) BrandRedSoft else BrandGreenSoft
                                )) {
                                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(if (prior) "原安排 v${task.version}" else "确认后 v${task.version}",
                                            fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (prior) BrandRed else BrandGreen)
                                        Text(task.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        Text("时间：${date(task.deadlineMillis)}", fontSize = 12.sp)
                                        Text("地点：${task.placeKeyword ?: "未设"}", fontSize = 12.sp)
                                        Text("备注：${task.detail.ifBlank { "无" }}", fontSize = 12.sp)
                                        Text("提醒：${date(task.remindAtMillis)}", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    } else Text("原事项已完成，不会再次修改。", color = BrandAmber)
                    proposal.changeSummary?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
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
                    Text(proposal.reviewSummary, fontSize = 13.sp, color = Color(0xFF334155))
                    if (proposal.action == ProposalAction.CANCEL) {
                        proposal.targetTask?.let { task ->
                            Text("将取消「${task.title}」· ${date(task.deadlineMillis)} · ${task.placeKeyword ?: "未设地点"}",
                                color = BrandRed, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (proposal.canChooseDeadline && proposal.patch.deadlineMillis != null) {
                        Text("待核对时间：${date(proposal.patch.deadlineMillis)}", color = BrandAmber)
                    }
                    var manualLink by remember(proposal) { mutableStateOf(false) }
                    if (proposal.pendingAction != null) {
                        TextButton(onClick = { manualLink = !manualLink }) {
                            Text(if (manualLink) "收起未完成清单" else "手动关联已有事项")
                        }
                        if (manualLink && active.isEmpty()) Text("当前没有未完成事项，可忽略此消息")
                    }
                    val candidates = proposal.candidates.filter { candidate -> active.any { it.id == candidate.id } }
                    (if (manualLink) active else candidates).forEach { task ->
                        TextButton(enabled = !saving, onClick = { onSelect(task) }) {
                            Text("${task.title} · ${task.placeKeyword.orEmpty()} · ${date(task.deadlineMillis)} · ${task.detail.take(40)}")
                        }
                    }
                    if (proposal.canCreateDelivery) {
                        TextButton(enabled = !saving, onClick = onCreateDelivery) { Text("作为新快递建卡") }
                    }
                }
                if (placeChoices.size > 1) {
                    Text("有多个同名地点，请选择具体地点。", color = BrandAmber)
                    placeChoices.forEach { place ->
                        FilterChip(selected = validPlaceId == place.id, enabled = !saving,
                            onClick = { selectedPlaceId = place.id }, label = { Text(placeChoiceLabel(place, placeChoices)) })
                    }
                }
                if (proposal.patch.deadlineMillis?.let { it <= System.currentTimeMillis() } == true) {
                    Text("解析出的时间已过，请核对后再确认。", color = BrandRed)
                } else if (proposal.action == ProposalAction.UPDATE && proposal.timeUncertain) {
                    Text("时间不确定，请对照原文核对。", color = BrandAmber)
                }

                HorizontalDivider()
                if (proposal.action == ProposalAction.CREATE && proposal.sourceTimestampMillis == null) {
                    Text("消息发送时间未知，请核对原文中的日期和时间。", fontSize = 11.sp, color = BrandAmber)
                }
                Text("来源：${proposal.sourceApp} · 引擎：${proposal.routeLayer}", fontSize = 11.sp, color = Color.Gray)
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
            Button(enabled = !saving && (placeChoices.size <= 1 || validPlaceId != null), onClick = {
                if (proposal.canChooseDeadline) showDeadlinePicker = true
                else onConfirm(chosenRemindAtMillis, hasExplicitChoice, validPlaceId)
            }) {
                Text(
                    if (saving) "正在保存…" else when (proposal.action) {
                        ProposalAction.UPDATE -> if (chosenRemindAtMillis != null) "确认更新并重挂闹钟" else "确认更新"
                        ProposalAction.CANCEL -> "确认取消并撤销提醒"
                        ProposalAction.NEEDS_REVIEW -> if (proposal.canChooseDeadline) "选择日期和时间" else "暂不修改"
                        ProposalAction.DUPLICATE -> "知道了，保留原事项"
                        ProposalAction.STALE_SOURCE -> "知道了（保留新安排）"
                        else -> if (chosenRemindAtMillis != null) "确认写入并设闹钟" else "确认写入清单"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("忽略此条") }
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
