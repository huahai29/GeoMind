package com.geomind.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.ui.theme.BrandAmber

internal fun candidateSummary(task: TaskEntity, date: (Long?) -> String) =
    listOfNotNull(task.title, task.placeKeyword, task.deadlineMillis?.let { date(it) }, task.detail.take(40))
        .map(String::trim).filter(String::isNotBlank).joinToString(" · ")

@Composable
internal fun ReviewCandidates(
    item: ParsedProposalItem, active: List<TaskEntity>, saving: Boolean, date: (Long?) -> String,
    onSelect: (TaskEntity) -> Unit, onStartNew: (String) -> Unit
) {
    val patch = item.patch
    val suggested = item.suggestedTitle()
    (patch.title ?: item.targetTask?.title ?: suggested)?.let { Text("事项  " + it) }
    patch.placeKeyword?.let { Text("地点  " + it) }
    patch.deadlineMillis?.let { Text("待核对时间  " + date(it), color = BrandAmber) }
    patch.detailAppend?.takeIf(String::isNotBlank)?.let { Text("补充要求  " + it) }
    val activeById = active.associateBy { it.id }
    val candidates = item.candidates.mapNotNull { activeById[it.id] }
    var manualLink by remember(item) { mutableStateOf(false) }
    if (item.pendingAction != null && active.isNotEmpty()) {
        TextButton(enabled = !saving, onClick = { manualLink = !manualLink }) {
            Text(if (manualLink) "收起未完成清单" else "手动关联已有事项")
        }
    }
    (if (manualLink) active else candidates).forEach { task ->
        OutlinedCard(enabled = !saving, onClick = { onSelect(task) }, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(candidateSummary(task, date), Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "选择此事项")
            }
        }
    }
    if (item.canStartNew) {
        var title by remember(item) { mutableStateOf(suggested.orEmpty()) }
        OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true,
            label = { Text("新事项标题") }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(enabled = !saving && title.isNotBlank(), onClick = { onStartNew(title) }) {
            Text("作为新事项创建")
        }
    }
}

@Composable
internal fun OcrCorrection(
    item: ParsedProposalItem, saving: Boolean, correct: (String?, String?) -> Boolean
) {
    var editText by remember(item) { mutableStateOf<Boolean?>(null) }
    var input by remember(item) { mutableStateOf("") }
    var invalid by remember(item) { mutableStateOf(false) }
    Text("黑底小字或翻拍可能识别有误，建议使用手机原生截图。", fontSize = 12.sp)
    Row {
        TextButton(enabled = !saving, onClick = {
            input = item.evidenceQuote; editText = true; invalid = false
        }) { Text("编辑识别文本") }
        if (item.action in setOf(ProposalAction.CREATE, ProposalAction.UPDATE, ProposalAction.NEEDS_REVIEW)) {
            TextButton(enabled = !saving, onClick = {
                input = item.patch.placeKeyword.orEmpty(); editText = false; invalid = false
            }) { Text("修改地点") }
        }
    }
    val textMode = editText ?: return
    AlertDialog(onDismissRequest = { editText = null },
        title = { Text(if (textMode) "编辑该条识别文本" else "修改地点") },
        text = {
            OutlinedTextField(value = input, onValueChange = { input = it; invalid = false },
                singleLine = !textMode, maxLines = if (textMode) 8 else 1,
                isError = invalid, supportingText = {
                    if (invalid) Text("请保留一条可识别的完整事项，原提议未修改。")
                })
        },
        confirmButton = {
            Button(enabled = !saving && input.isNotBlank(), onClick = {
                if (correct(input.takeIf { textMode }?.trim(), input.takeUnless { textMode })) editText = null
                else invalid = true
            }) { Text(if (textMode) "在本机重新解析" else "应用地点") }
        },
        dismissButton = { TextButton(onClick = { editText = null }) { Text("取消") } })
}
