package com.geomind.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.viewmodel.PasteIntentExperimentViewModel

@Composable
internal fun AddOrParseDialog(
    openPasteTab: Boolean,
    places: List<PlaceEntity>,
    formatTime: (Long?) -> String,
    onDismiss: () -> Unit,
    saving: Boolean,
    onAddManual: (String, String, TaskCategory, Long?, String?, Long?, Long?) -> Unit,
    onAnalyzeText: (String, String, Long?) -> Unit,
    experimentState: PasteIntentExperimentViewModel.State,
    onExperimentToggle: (Boolean) -> Unit,
    onExperimentInputChanged: () -> Unit,
    onExperimentClose: () -> Unit,
    onExperimentRun: (String, String, Long?) -> Unit,
    onPickScreenshots: () -> Unit
) {
    var modeTab by rememberSaveable { mutableIntStateOf(if (openPasteTab) 1 else 0) }
    var title by rememberSaveable { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf("") }
    var selectedPlaceId by rememberSaveable { mutableStateOf<Long?>(null) }
    var customPlaceKeyword by rememberSaveable { mutableStateOf("") }
    var deadline by rememberSaveable { mutableStateOf<Long?>(null) }
    // 默认不设闹钟，用户点击按钮通过月历+双滚轮自选时间
    var selectedRemindAtMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var allowLate by androidx.compose.runtime.remember(deadline, selectedRemindAtMillis) { mutableStateOf(false) }
    var showAlarmPicker by rememberSaveable { mutableStateOf(false) }

    var inputText by rememberSaveable { mutableStateOf("") }
    var sourceName by rememberSaveable { mutableStateOf("QQ · 软件2301通知群") }
    var simulateStaleOldMsg by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            TabRow(selectedTabIndex = modeTab) {
                Tab(enabled = !saving, selected = modeTab == 0, onClick = {
                    if (modeTab == 1) onExperimentClose()
                    modeTab = 0
                }, text = { Text("手动建清单") })
                Tab(enabled = !saving, selected = modeTab == 1, onClick = { modeTab = 1 }, text = { Text("解析通知/截屏") })
            }
        },
        text = {
            if (modeTab == 0) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("事项标题") }, singleLine = true,
                        isError = title.isBlank(), supportingText = { if (title.isBlank()) Text("请填写事项标题") })
                    OutlinedTextField(value = detail, onValueChange = { detail = it }, label = { Text("备注（取件码/必带物品）") })
                    DeadlineControl(deadline, !saving) { deadline = it }

                    // 可选闹钟设置区（默认未设置）
                    AlarmPickerControlRow(
                        remindAtMillis = selectedRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = { selectedRemindAtMillis = null }
                    )

                    LateReminderWarning(null, deadline, selectedRemindAtMillis, allowLate, saving, formatTime,
                        { selectedRemindAtMillis = it }, { allowLate = true })
                    Text("绑定顺路地点（或下方输入未建档新地点）：", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = selectedPlaceId == null,
                            onClick = { selectedPlaceId = null },
                            label = { Text("不选/自定义", fontSize = 11.sp) }
                        )
                        places.forEach { p ->
                            FilterChip(
                                selected = selectedPlaceId == p.id,
                                onClick = {
                                    selectedPlaceId = p.id
                                    customPlaceKeyword = ""
                                },
                                label = { Text(p.name, fontSize = 11.sp) }
                            )
                        }
                    }
                    if (selectedPlaceId == null) {
                        OutlinedTextField(
                            value = customPlaceKeyword,
                            onValueChange = { customPlaceKeyword = it },
                            label = { Text("自定义地点（未建档楼会标“新地点待选点”）") },
                            singleLine = true
                        )
                    }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPickScreenshots,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🖼️ 选择截屏图片离线识字（最多 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张）", fontSize = 13.sp)
                    }
                    Text("或粘贴文本 / 一键填入校园验收样例：", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BrandBlue)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            sourceName = "QQ · 软件2301通知群"
                            simulateStaleOldMsg = false
                            inputText = "明天上午的大物实验改到实验楼B301，预习报告照常带；另外体测补测明天下午4点在南区操场，必带校园卡"
                            onExperimentInputChanged()
                        }) { Text("① 换教室+体测", fontSize = 11.sp) }

                        OutlinedButton(onClick = {
                            sourceName = "短信 · 丰巢快递柜"
                            simulateStaleOldMsg = false
                            inputText = "【丰巢】您的包裹已转放5号楼丰巢柜，新取件码884210，超18小时开始收费，联系13812345678"
                            onExperimentInputChanged()
                        }) { Text("② 快递换柜+脱敏", fontSize = 11.sp) }

                        OutlinedButton(onClick = {
                            sourceName = "相册旧截屏 (2天前)"
                            simulateStaleOldMsg = true
                            inputText = "通知：大物实验课仍在三教204上课"
                            onExperimentInputChanged()
                        }) { Text("③ 旧截屏防倒覆盖", fontSize = 11.sp) }
                    }
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = {
                            inputText = it
                            simulateStaleOldMsg = false
                            onExperimentInputChanged()
                        },
                        modifier = Modifier.testTag("paste-notice-input"),
                        label = { Text("粘贴 QQ/微信/短信 或分享的 OCR 文本") },
                        minLines = 3
                    )
                    if (simulateStaleOldMsg) {
                        Text("样例消息模拟于 48 小时前发送", fontSize = 11.sp, color = BrandAmber)
                    }
                    PasteIntentExperimentPanel(
                        state = experimentState,
                        canRun = !saving && inputText.isNotBlank(),
                        canToggle = !saving,
                        onToggle = onExperimentToggle,
                        onRun = {
                            val ts = if (simulateStaleOldMsg) System.currentTimeMillis() - 48L * 3600_000L else null
                            onExperimentRun(inputText, sourceName, ts)
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(enabled = !saving && (if (modeTab == 0)
                title.isNotBlank() && (allowLate || !lateReminder(deadline, selectedRemindAtMillis))
                else inputText.isNotBlank()), onClick = {
                if (modeTab == 0) {
                    onAddManual(
                        title,
                        detail,
                        TaskCategory.LIFE,
                        selectedPlaceId,
                        customPlaceKeyword.takeIf { it.isNotBlank() },
                        deadline,
                        selectedRemindAtMillis
                    )
                } else {
                    val ts = if (simulateStaleOldMsg) System.currentTimeMillis() - 48L * 3600_000L else null
                    onAnalyzeText(inputText, sourceName, ts)
                }
            }) {
                Text(
                    when {
                        modeTab == 1 -> "开始解析"
                        selectedRemindAtMillis != null -> "保存并设闹钟"
                        else -> "保存事项"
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
                selectedRemindAtMillis = millis
                showAlarmPicker = false
            }
        )
    }
}

internal fun placeChoiceLabel(place: PlaceEntity, choices: List<PlaceEntity>): String =
    if (choices.count { it.name == place.name } <= 1) place.name
    else String.format(java.util.Locale.ROOT, "%s · %.5f, %.5f", place.name, place.latitude, place.longitude)

@Composable
internal fun DeadlineControl(deadline: Long?, enabled: Boolean, onChange: (Long?) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val formatted = deadline?.let {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(it))
    }
    Text("截止/开始时间  " + (formatted ?: "未设置") + "（不自动响铃）", fontSize = 13.sp)
    Row {
        OutlinedButton(enabled = enabled, onClick = { picking = true }) {
            Text(if (deadline == null) "选择日期和时间" else "修改时间")
        }
        if (deadline != null) TextButton(enabled = enabled, onClick = { onChange(null) }) { Text("清除时间") }
    }
    if (picking) DateTimeWheelPickerDialog(
        initialMillis = deadline, title = "选择截止/开始时间", allowPast = true,
        onDismiss = { picking = false }, onConfirm = { picking = false; onChange(it) }
    )
}
