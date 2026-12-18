package com.geomind.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.ui.theme.BrandRed
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.ImportViewModel
import com.geomind.app.viewmodel.PasteIntentExperimentViewModel
import com.geomind.app.viewmodel.ProposalViewModel
import com.geomind.app.viewmodel.TaskViewModel
import java.util.UUID
import kotlinx.coroutines.launch

internal class TaskDialogs(
    showAddDialogState: MutableState<Boolean>,
    openPasteTabState: MutableState<Boolean>,
    editingTaskIdState: MutableState<Long?>
) {
    var showAddDialog by showAddDialogState
    var openPasteTab by openPasteTabState
    var editingTask by mutableStateOf<TaskEntity?>(null)
    var editingTaskId by editingTaskIdState
    var confirmCompleteTask by mutableStateOf<TaskEntity?>(null)
    var confirmDeleteTask by mutableStateOf<TaskEntity?>(null)
}

@Composable
internal fun TaskDialogs.Render(
    appVm: AppViewModel,
    taskVm: TaskViewModel,
    importVm: ImportViewModel,
    proposalVm: ProposalViewModel,
    pasteExperimentVm: PasteIntentExperimentViewModel,
    snackbarHostState: SnackbarHostState,
    requestReminderPermission: (Long?) -> Unit,
    launchScreenshotPicker: () -> Unit
) {
    val tasks by appVm.tasks.collectAsState()
    val places by appVm.places.collectAsState()
    val proposals by proposalVm.pendingProposals.collectAsState()
    val isConfirming by proposalVm.isConfirming.collectAsState()
    val savingManual by taskVm.savingManual.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val editStateHolder = rememberSaveableStateHolder()
    val closeEdit = {
        editingTaskId?.let(editStateHolder::removeState)
        editingTaskId = null
        editingTask = null
    }
    LaunchedEffect(editingTaskId) {
        val id = editingTaskId ?: return@LaunchedEffect
        taskVm.observeEditTarget(id).collect { latest ->
            if (editingTaskId == id) {
                if (latest == null) {
                    closeEdit()
                    taskVm.shareEditTargetDeleted()
                } else {
                    editingTask = latest
                }
            }
        }
    }
    // 弹窗 1：手动建清单 / 粘贴消息或选截屏（最多 9 张）离线 OCR 解析
    if (showAddDialog) {
        val experimentState by pasteExperimentVm.state.collectAsState()
        DisposableEffect(pasteExperimentVm) { onDispose { pasteExperimentVm.close() } }
        AddOrParseDialog(
            openPasteTab = openPasteTab,
            saving = savingManual,
            places = places,
            formatTime = appVm::formatTime,
            onDismiss = { showAddDialog = false },
            onAddManual = { title, detail, cat, placeId, customPlace, deadline, remindMillis ->
                taskVm.addManualTask(
                    title = title,
                    detail = detail,
                    category = cat,
                    placeId = placeId,
                    placeKeywordOverride = customPlace,
                    deadlineMillis = deadline,
                    customRemindAtMillis = remindMillis,
                    onSaved = { requestReminderPermission(remindMillis) }
                )
            },
            onAnalyzeText = { text, source, ts ->
                importVm.analyzeIncomingText(text, source, ts)
                showAddDialog = false
            },
            experimentState = experimentState,
            onExperimentToggle = pasteExperimentVm::toggle,
            onExperimentInputChanged = pasteExperimentVm::inputChanged,
            onExperimentClose = pasteExperimentVm::close,
            onExperimentRun = pasteExperimentVm::run,
            onPickScreenshots = {
                showAddDialog = false
                launchScreenshotPicker()
            }
        )
    }

    // 弹窗 1.5：手动编辑事项（默认保留原状态，支持月历+滚轮自由设置/编辑/关闭闹钟）
    editingTask?.takeIf { it.id == editingTaskId }?.let { target ->
        editStateHolder.SaveableStateProvider(target.id) {
            val operationId = rememberSaveable { UUID.randomUUID().toString() }
            var savingEdit by remember(target.id) { mutableStateOf(false) }
            EditTaskDialog(
                task = target,
                saving = savingEdit,
                places = places,
                formatTime = appVm::formatTime,
                onDismiss = closeEdit,
                onSave = { title, detail, placeKw, explicitPlaceId, newRemindAtMillis, newDeadline ->
                    savingEdit = true
                    taskVm.editTask(
                        task = target,
                        newTitle = title,
                        newDetail = detail,
                        newPlaceKeyword = placeKw,
                        explicitPlaceId = explicitPlaceId,
                        newRemindAtMillis = newRemindAtMillis,
                        newDeadlineMillis = newDeadline,
                        operationId = operationId,
                        onFinished = { savingEdit = false },
                        onConflict = { latest -> if (editingTask?.id == latest.id) editingTask = latest },
                        onSaved = {
                            requestReminderPermission(newRemindAtMillis)
                            if (editingTaskId == target.id) closeEdit()
                        }
                    )
                }
            )
        }
    }

    // 弹窗 2：事项补充与变更核对（默认不擅自设闹钟，支持按需点选闹钟时间）
    val currentProposal = proposals.firstOrNull()
    if (currentProposal != null) {
        androidx.compose.runtime.key(currentProposal.operationId) {
            ProposalDiffConfirmDialog(
                proposal = currentProposal,
                active = tasks.filter { !it.isCompleted && it.cancelledAtMillis == null },
                places = places,
                remainingCount = proposals.size,
                saving = isConfirming,
                formatTime = appVm::formatTime,
                onSelect = { proposalVm.selectCandidate(currentProposal, it) },
                onSelectDeadline = { proposalVm.selectProposalDeadline(currentProposal, it) },
                onStartNew = { proposalVm.startNewTask(currentProposal, it) },
                onCorrectOcr = { text, place -> proposalVm.correctOcr(currentProposal, text, place) },
                onCreateDelivery = { proposalVm.createDeliveryFromProposal(currentProposal) },
                onConfirm = { chosenRemindMillis, hasExplicitChoice, selectedPlaceId, keepOriginal ->
                    proposalVm.confirmProposal(
                        proposal = currentProposal,
                        chosenRemindAtMillis = chosenRemindMillis,
                        hasExplicitRemindChoice = hasExplicitChoice,
                        selectedPlaceId = selectedPlaceId,
                        keepOriginal = keepOriginal,
                        onSaved = requestReminderPermission
                    )
                },
                onDismiss = { proposalVm.dismissProposal(currentProposal) }
            )
        }
    }

    // 弹窗 3：防误触确认已解决（确认后移入「已解决」文件夹，底部附带 5 秒「撤销」按钮）
    confirmCompleteTask?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmCompleteTask = null },
            title = { Text("是否已解决？", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = buildString {
                        append("确认后「${target.title}」将移入「📂 已解决」文件夹。")
                        if (target.remindAtMillis != null) {
                            append("\n同时会自动撤销该事项的定时闹钟提醒（误点可在底部撤销恢复）。")
                        }
                    },
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmCompleteTask = null
                        taskVm.toggleTaskCompleted(target) { completed ->
                            coroutineScope.launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = "已移入「已解决」文件夹",
                                    actionLabel = "撤销",
                                    duration = SnackbarDuration.Short
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    taskVm.toggleTaskCompleted(completed)
                                }
                            }
                        }
                    }
                ) {
                    Text("已解决")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCompleteTask = null }) { Text("暂未解决") }
            }
        )
    }

    // 弹窗 4：防误触确认删除
    confirmDeleteTask?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteTask = null },
            title = { Text("确认删除该事项？", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "删除「${target.title}」后无法恢复，对应定时闹钟也会一并撤销。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed),
                    onClick = {
                        confirmDeleteTask = null
                        taskVm.deleteTask(target)
                    }
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTask = null }) { Text("取消") }
            }
        )
    }
}
