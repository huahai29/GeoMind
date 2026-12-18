package com.geomind.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.geomind.app.service.LocalAssistSettings

@Composable
internal fun LocalAssistControls() {
    val prefs = LocalAssistSettings.prefs(LocalContext.current)
    var enabled by remember { mutableStateOf(prefs.getBoolean(LocalAssistSettings.MODEL, true)) }
    var today by remember { mutableStateOf(prefs.getBoolean(LocalAssistSettings.REFERENCE, false)) }
    Row {
        Text("L1.5 · 本地小模型 v0.3 自动补漏", Modifier.weight(1f))
        Switch(enabled, {
            enabled = it
            prefs.edit().putBoolean(LocalAssistSettings.MODEL, it).apply()
        })
    }
    Text("对粘贴、截图和已授权通知的未识别片段评分。候选需确认后保存。关闭后仍会执行 L1 规则。", style = MaterialTheme.typography.bodySmall)
    Row {
        Text("粘贴缺少发送时间时，以今天推算相对日期", Modifier.weight(1f))
        Switch(today, {
            today = it
            prefs.edit().putBoolean(LocalAssistSettings.REFERENCE, it).apply()
        })
    }
    var polish by remember { mutableStateOf(prefs.getBoolean("polish", false)) }
    Row {
        Text("允许 L2 优化过长或笼统的标题", Modifier.weight(1f))
        Switch(polish, {
            polish = it
            prefs.edit().putBoolean("polish", it).apply()
        })
    }
    Text("默认关闭。仍需云端授权，会发送对应脱敏片段，仅采纳标题，不改时间地点。", style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
}

@Composable
internal fun ConversationKeywords(app: String, filter: String, change: (String) -> Unit) {
    val prefs = LocalAssistSettings.prefs(LocalContext.current)
    val key = "keywords_" + app
    var words by remember(app) { mutableStateOf(prefs.getStringSet(key, emptySet()).orEmpty().toSet()) }
    var editing by remember(app) { mutableStateOf<String?>(null) }
    fun save(updated: Set<String>) {
        words = updated
        prefs.edit().putStringSet(key, updated).apply()
        editing = null
    }
    OutlinedTextField(filter, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("按关键词筛选候选会话") })
    val word = filter.trim()
    Row {
        TextButton(enabled = word.length in 1..40 && words.none { it != editing && it.equals(word, true) },
            onClick = { save(words.filterNot { it == editing }.toSet() + word); change(word) }) {
            Text(if (editing == null) "保存关键词" else "保存修改")
        }
        TextButton(onClick = { editing = null; change("") }) { Text("清除筛选") }
    }
    Text("点关键词筛选已发现的会话，仍需手动确认监听。最多 40 字。", style = MaterialTheme.typography.bodySmall)
    words.sorted().forEach { value ->
        Row(Modifier.fillMaxWidth()) {
            TextButton(onClick = { editing = null; change(value) }, modifier = Modifier.weight(1f)) { Text(value) }
            TextButton(onClick = { editing = value; change(value) }) { Text("编辑") }
            TextButton(onClick = { save(words - value); change("") }) { Text("删除") }
        }
    }
}
