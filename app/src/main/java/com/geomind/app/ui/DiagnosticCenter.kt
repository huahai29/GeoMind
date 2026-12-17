package com.geomind.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.geomind.app.performance.Outcome
import com.geomind.app.viewmodel.DiagnosticActions
import java.util.Locale

@Composable
internal fun DiagnosticCenter(actions: DiagnosticActions) {
    val active by actions.enabled.collectAsState()
    val panel by actions.panel.collectAsState()
    val lost by actions.dropped.collectAsState()
    var clearing by remember { mutableStateOf(false) }
    val csv = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
        uri?.let { actions.export(it, true) }
    }
    val json = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        uri?.let { actions.export(it, false) }
    }
    Disclosure("性能诊断中心 · " + if (active) "采集中" else "已关闭") {
        LaunchedEffect(actions) { actions.refresh() }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("开启后持续记录耗时、结果码、采样时间、机型及版本，重启后继续。仅本机保留最近 10,000 条，不记录原文、截图或坐标，不自动上传。")
            Text(actions.build, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.toggle(!active) }, enabled = !panel.busy) {
                    Text(if (active) "停止采集" else "同意并开启采集")
                }
                TextButton(onClick = actions::refresh, enabled = !panel.busy) { Text("刷新统计") }
            }
            panel.message?.let { Text(it) }
            if (lost > 0) Text("本次运行丢失 $lost 条记录，请检查存储空间")
            Text("当前构建 · ${panel.summaries.sumOf { it.n }} 条", style = MaterialTheme.typography.titleMedium)
            if (panel.summaries.isEmpty()) Text("开启后试试导入截图或规划路线，再返回刷新。")
            panel.summaries.forEach { row ->
                HorizontalDivider()
                Text("${row.metric.title} · ${row.n} 次", style = MaterialTheme.typography.titleSmall)
                if (row.metric.unit != "次") {
                    val avg = String.format(Locale.ROOT, "%.1f", row.average)
                    Text("均值 $avg · P50 ${row.p50} · P95 ${row.p95} · 最大 ${row.max} ${row.metric.unit}",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(row.outcomes.entries.joinToString(" · ") { (code, n) ->
                    val label = when (code) {
                        Outcome.OK -> "完成"
                        Outcome.EMPTY -> "无结果"
                        Outcome.FAILED -> "失败"
                        Outcome.PARTIAL -> "部分完成"
                        Outcome.CANCELLED -> "取消"
                        Outcome.ESTIMATE -> "估算"
                    }
                    "$label $n"
                }, style = MaterialTheme.typography.bodySmall)
            }
            Text("全部构建共 ${panel.count} 条。导出包含机型和采样时间，仅分享给可信人员。清空不会删除已导出的文件。")
            Row {
                val ready = panel.count > 0 && !panel.busy
                TextButton({ csv.launch("GeoMind.csv") }, enabled = ready) { Text("导出 CSV") }
                TextButton({ json.launch("GeoMind.json") }, enabled = ready) { Text("导出 JSON") }
                TextButton({ clearing = true }, enabled = !panel.busy) { Text("清空") }
            }
        }
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text("停止采集并清空全部版本的性能记录？") },
        confirmButton = { TextButton({ clearing = false; actions.clear() }) { Text("确认清空") } },
        dismissButton = { TextButton({ clearing = false }) { Text("取消") } }
    )
}
