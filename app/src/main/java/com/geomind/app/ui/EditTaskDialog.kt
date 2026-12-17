package com.geomind.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandRed

@Composable
internal fun EditTaskDialog(
    task: TaskEntity,
    saving: Boolean,
    places: List<PlaceEntity>,
    formatTime: (Long?) -> String,
    onDismiss: () -> Unit,
    onSave: (String, String, String?, Long?, Long?, Long?) -> Unit
) {
    var draft by rememberSaveable(stateSaver = Saver(
        save = { it.pack() }, restore = EditTaskDraft::unpack
    )) { mutableStateOf(EditTaskDraft(task)) }
    val (title, detail, placeKeyword, selectedPlaceId, selectedRemindAtMillis) = draft.current
    var showAlarmPicker by rememberSaveable { mutableStateOf(false) }
    var allowLate by androidx.compose.runtime.remember(task.version, draft.current.deadline, selectedRemindAtMillis) { mutableStateOf(false) }
    LaunchedEffect(task) { draft = draft.rebase(task) }
    val ambiguousPlace = placeKeyword != task.placeKeyword.orEmpty() && selectedPlaceId == null &&
        TaskUpdateEngine.placeCandidates(placeKeyword, places).size > 1

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("编辑事项（当前 v${task.version}）", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.conflict) {
                    Text("已保留你的修改。请对照 v${task.version} 后再保存。", color = BrandAmber)
                    Text("当前版本 · ${task.title}\n地点 ${task.placeKeyword ?: "未指定"} · 闹钟 ${formatTime(task.remindAtMillis)}\n备注 ${task.detail.ifBlank { "无" }}",
                        fontSize = 12.sp)
                }
                OutlinedTextField(value = title, enabled = !saving,
                        onValueChange = { draft = draft.copy(current = draft.current.copy(title = it)) }, label = { Text("事项标题") }, singleLine = true,
                        isError = title.isBlank(), supportingText = { if (title.isBlank()) Text("请填写事项标题") })
                OutlinedTextField(value = detail, enabled = !saving,
                    onValueChange = { draft = draft.copy(current = draft.current.copy(detail = it)) }, label = { Text("备注/必带物品") })
                OutlinedTextField(
                    value = placeKeyword,
                    enabled = !saving,
                    onValueChange = {
                        draft = draft.copy(current = draft.current.copy(place = it, placeId = null))
                    },
                    label = { Text("地点/教室（改未建档楼会清旧绑定）") },
                    singleLine = true
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    places.forEach { p ->
                        FilterChip(
                            selected = selectedPlaceId == p.id,
                            enabled = !saving,
                            onClick = {
                                draft = draft.copy(current = draft.current.copy(place = p.name, placeId = p.id))
                            },
                            label = { Text(placeChoiceLabel(p, places), fontSize = 11.sp) }
                        )
                    }
                }
                HorizontalDivider()
                DeadlineControl(draft.current.deadline, !saving) {
                    draft = draft.copy(current = draft.current.copy(deadline = it))
                }
                if (ambiguousPlace) Text("有多个同名地点，请选择具体地点。", color = BrandAmber)
                AlarmPickerControlRow(
                    remindAtMillis = selectedRemindAtMillis,
                    formatTime = formatTime,
                    onOpenPicker = { showAlarmPicker = true },
                    onClear = { draft = draft.copy(current = draft.current.copy(reminder = null)) }
                )
                LateReminderWarning(task, draft.current.deadline, selectedRemindAtMillis, allowLate, saving, formatTime,
                    { draft = draft.copy(current = draft.current.copy(reminder = it)) }, { allowLate = true })
            }
        },
        confirmButton = {
            Button(enabled = !saving && title.isNotBlank() && !ambiguousPlace && !draft.needsRebase(task) &&
                (allowLate || !lateReminder(draft.current.deadline, selectedRemindAtMillis)), onClick = {
                onSave(
                    title,
                    detail,
                    placeKeyword.takeIf { it.isNotBlank() },
                    selectedPlaceId,
                    selectedRemindAtMillis, draft.current.deadline
                )
            }) {
                Text(
                    when {
                        saving -> "正在保存…"
                        selectedRemindAtMillis != null && selectedRemindAtMillis == task.remindAtMillis -> "保存并重挂闹钟"
                        selectedRemindAtMillis != null -> "保存并设闹钟"
                        task.remindAtMillis != null -> "保存并关闭闹钟"
                        else -> "保存修改"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        }
    )

    if (showAlarmPicker) {
        DateTimeWheelPickerDialog(
            initialMillis = selectedRemindAtMillis,
            onDismiss = { showAlarmPicker = false },
            onConfirm = { millis ->
                draft = draft.copy(current = draft.current.copy(reminder = millis))
                showAlarmPicker = false
            }
        )
    }
}

@Composable
internal fun AlarmPickerControlRow(
    remindAtMillis: Long?,
    formatTime: (Long?) -> String,
    onOpenPicker: () -> Unit,
    onClear: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (remindAtMillis != null) BrandBlueSoft.copy(alpha = 0.55f) else Color(0xFFF1F5F9)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (remindAtMillis != null) "🔔 闹钟提醒已开启" else "🔕 闹钟提醒（默认未设置）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (remindAtMillis != null) BrandBlue else Color(0xFF334155)
                )
                Text(
                    text = if (remindAtMillis != null) "响铃时间：${formatTime(remindAtMillis)}" else "不主动响铃打扰，按需点击设置",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (remindAtMillis != null) {
                    TextButton(onClick = onClear) {
                        Text("关闭", fontSize = 12.sp, color = BrandRed)
                    }
                }
                OutlinedButton(onClick = onOpenPicker) {
                    Text(if (remindAtMillis != null) "编辑闹钟" else "设置闹钟", fontSize = 12.sp)
                }
            }
        }
    }
}
