package com.geomind.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import com.geomind.app.diagnostics.*
import com.geomind.app.viewmodel.TraceActions
import java.util.UUID

@Composable
internal fun FlowDiagnosticCenter(actions: TraceActions) {
    val panel by actions.panel.collectAsState()
    val message by actions.message.collectAsState()
    var checked by remember { mutableStateOf(emptySet<UUID>()) }
    var expanded by remember { mutableStateOf(false) }
    var limit by remember { mutableStateOf(10) }
    var combined by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var photo by rememberSaveable { mutableStateOf<UUID?>(null) }
    var confirmPhoto by remember { mutableStateOf<UUID?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val traceFile = rememberLauncherForActivityResult(CreateDocument("application/json")) {
        it?.let { uri -> actions.export(uri, null) }
    }
    val sampleFile = rememberLauncherForActivityResult(CreateDocument("application/json")) {
        if (it != null && exporting.isNotEmpty()) actions.export(it, exporting.map(UUID::fromString).toSet(), combined)
        exporting = arrayListOf()
    }
    val photoResult: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null) photo?.let { actions.exportPhoto(uri, it) }
        photo = null
    }
    val pngFile = rememberLauncherForActivityResult(CreateDocument("image/png"), photoResult)
    val jpegFile = rememberLauncherForActivityResult(CreateDocument("image/jpeg"), photoResult)
    Disclosure("开发测试记录 · V3.3.2 · " + if (panel.active) "记录中" else "已停止") {
        Text("只在当前进程有效。记录已勾选应用的来件、刷新、导入及解析阶段，不含通知正文、群名、原图或系统标识。最多 1000 个步骤，导出含版本、机型、系统版本和采样时间。系统没回调时无法证明收过通知。")
        Button({ actions.session(!panel.active); checked = emptySet(); expanded = false; limit = 10 }) {
            Text(if (panel.active) "停止记录（暂留本次数据）" else "开始测试并记录脱敏样本（替换上次）")
        }
        if (panel.samples.isNotEmpty()) TextButton({
            checked = if (checked.containsAll(panel.samples.map { it.id })) emptySet() else panel.samples.map { it.id }.toSet()
        }) { Text("全选 / 取消全选 · 导出含文案、判断步骤和纠错") }
        val selected = checked.intersect(panel.samples.map { it.id }.toSet())
        TextButton({ combined = false; exporting = selected.mapTo(arrayListOf()) { it.toString() }; sampleFile.launch("GeoMind-selected-samples.json") }, enabled = selected.isNotEmpty()) {
            Text("我已核对，导出选中的 ${selected.size} 条样本")
        }
        if (panel.samples.isNotEmpty()) Button({
            combined = true
            exporting = selected.mapTo(arrayListOf()) { it.toString() }
            sampleFile.launch("GeoMind-review.json")
        }, enabled = selected.isNotEmpty()) { Text("导出选中样本 + 全部诊断步骤") }
        Text("步骤：${panel.eventCount}，已淘汰：${panel.evicted}")
        panel.recent.forEach { Text("${it.id.toString().take(8)} · ${it.step.explanation()}（${it.count}）", style = MaterialTheme.typography.bodySmall) }
        TextButton({ traceFile.launch("GeoMind-steps.json") }, enabled = panel.eventCount > 0) { Text("只导出诊断步骤") }
        HorizontalDivider()
        Text("开始测试默认记录脱敏样本，可单独关闭。每次手动粘贴（含小模型开关试跑）或相册导入的文字和识别结果会自动留在本机内存，包括识别出 0 条的情况。保留最近 100 条。规则不能保证遮住姓名等隐私，请只用测试材料；逐条检查后再导出。不上传、不自动训练。")
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Switch(checked = panel.armed, onCheckedChange = actions::samples, enabled = panel.active)
            Text("保存脱敏文案与判断结果（${panel.samples.size}/100）")
        }
        Text("原图默认不留。以下仅授权下一次从相册主动选入的一张原图（PNG/JPEG ≤3 MiB）；多选不保留。最多 2 张，含图片内原本的所有隐私，只在内存，不随 JSON 导出。")
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Switch(checked = panel.photoArmed, onCheckedChange = actions::original, enabled = panel.active && panel.armed)
            Text("保留下一张手动选择的原图")
        }
        panel.photos.forEach { id ->
            Row {
                Text("原图 ${id.toString().take(8)}")
                TextButton({ confirmPhoto = id }) { Text("单独导出") }
                TextButton({ actions.deletePhoto(id) }) { Text("删除") }
            }
        }
        if (panel.samples.isNotEmpty()) TextButton({
            expanded = !expanded
            limit = 10
        }) { Text(if (expanded) "收起测试样本" else "查看测试样本（${panel.samples.size}）") }
        if (expanded) panel.samples.take(limit).forEach { s -> key(s.id) {
            Text("${s.entry} · ${s.input.take(70)}", maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            Text(s.output.lineSequence().firstOrNull().orEmpty(), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(s.id in checked, { v -> checked = if (v) checked + s.id else checked - s.id })
                TextButton({ actions.edit(s.id) }) { Text("审阅 ${s.id.toString().take(8)}") }
                TextButton({ actions.delete(s.id); checked -= s.id }) { Text("删除") }
            }
        } }
        if (expanded && limit < panel.samples.size) TextButton({ limit += 10 }) { Text("加载更多（每次 10 条）") }
        TextButton({ confirmClear = true }) { Text("停止并清空测试记录、样本和原图") }
        if (message.isNotEmpty()) Text(message)
    }
    panel.draft?.let { row -> key(row.id) { SampleEditor(row, actions) } }
    confirmPhoto?.let { id -> AlertDialog(
        onDismissRequest = { confirmPhoto = null }, title = { Text("导出未脱敏原图？") },
        text = { Text("可能含联系人、聊天内容、取件码或位置。文件不会随清空本机记录删除。") },
        confirmButton = { TextButton({ confirmPhoto = null; photo = id
            val name = "GeoMind-original-${id.toString().take(8)}"
            when (actions.photoMime(id)) { "image/png" -> pngFile.launch("$name.png"); "image/jpeg" -> jpegFile.launch("$name.jpg"); else -> Unit } }) { Text("选择保存位置") } },
        dismissButton = { TextButton({ confirmPhoto = null }) { Text("取消") } }
    ) }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("清空本次开发测试？") },
        text = { Text("不会删除已手动导出的文件。") },
        confirmButton = { TextButton({ confirmClear = false; checked = emptySet(); actions.clear() }) { Text("清空") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("取消") } }
    )
}

@Composable
private fun SampleEditor(row: Sample, actions: TraceActions) {
    var input by remember(row) { mutableStateOf(row.input) }
    var output by remember(row) { mutableStateOf(row.output) }
    var expected by remember(row) { mutableStateOf(row.correction) }
    AlertDialog(onDismissRequest = actions::close, title = { Text("本地核对样本") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("请删除姓名、学号、联系方式等。机器预测不是人工标签。")
            val scores = row.decisions.filter { it.step == Step.ASSIST_SCORE }
            if (scores.isNotEmpty()) Text("模型评分 " + scores.take(10).joinToString { "${it.count / 10000.0}%" })
            OutlinedTextField(input, { input = it.take(4500) }, label = { Text("脱敏输入") })
            OutlinedTextField(output, { output = it.take(4500) }, label = { Text("识别结果（可遮盖）") })
            listOf("正确", "误报", "漏识别", "时间错误", "地点错误").chunked(3).forEach { labels ->
                Row { labels.forEach { label ->
                    TextButton({ expected = "$label " + expected }) { Text(label) }
                } }
            }
            OutlinedTextField(expected, { expected = it.take(4500) }, label = { Text("人工期望（选填）") })
        }
    }, confirmButton = { TextButton({ actions.save(row.id, input, output, expected) }) { Text("保存修改") } },
        dismissButton = { TextButton(actions::close) { Text("关闭") } })
}
