package com.geomind.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.missingBroadcast
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import java.text.SimpleDateFormat
import java.util.*

internal fun suggestPlaceName(current: String, edited: Boolean, poi: String?): String =
    if (edited && current.isNotBlank()) current else poi?.trim()?.takeIf(String::isNotEmpty) ?: current

internal fun permissionsReady(grants: List<Boolean>, connected: Boolean) =
    grants.size == 4 && grants.all { it } && connected

@Composable
internal fun Disclosure(title: String, initiallyOpen: Boolean = false, ready: Boolean = false, content: @Composable () -> Unit) {
    var open by rememberSaveable(initiallyOpen) { mutableStateOf(initiallyOpen) }
    Card(colors = CardDefaults.cardColors(containerColor = if (ready) BrandGreenSoft else Color.White),
        shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                color = if (ready) BrandGreen else Color(0xFF1E293B))
            RotatingChevron(open)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
internal fun PrivacyRecords(onClear: () -> Unit) {
    val guard = NotificationCaptureStore.guard
    val counts by guard.counts.collectAsState()
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.CHINA) }
    Disclosure("隐私保护记录") {
        Text("已授权解析 " + counts.authorized + "  ·  未授权拦截 " + counts.blocked + "  ·  汇总跳过 " + counts.summaries, fontSize = 13.sp)
        Text("未授权正文读取 " + counts.unauthorizedReads + " 次   未授权云端请求 " + counts.unauthorizedSends + " 次",
            color = if (counts.unauthorizedReads + counts.unauthorizedSends == 0) BrandGreen else BrandAmber, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("诊断模式", Modifier.weight(1f))
            Switch(counts.diagnostic, guard::diagnostics)
        }
        if (counts.diagnostic) counts.records.forEach { row ->
            val m = row.fields
            Text(clock.format(Date(row.time)) + " · " + m.pkg + " · " + row.result, fontSize = 12.sp)
            if (m.pkg in setOf("com.tencent.mm","com.alibaba.android.rimet")) {
                val flags = listOf("汇总" to m.summary, "会话标题" to m.conversation, "标题" to m.title,
                    "大标题" to m.bigTitle, "会话样式标题" to m.styleConversation, "副标题" to m.subText)
                Text(flags.joinToString("  ") { it.first + if (it.second) "✓" else "–" }, fontSize = 11.sp)
            }
        }
        Text("仅统计处理结果，不保存消息内容。当前进程内有效。", fontSize = 12.sp)
        TextButton(onClick = onClear) { Text("清空隐私诊断") }
    }
}

@Composable
internal fun ReminderRecords(
    events: List<ReminderTrace>, tasks: List<TaskEntity>, hidden: Boolean, onCheck: () -> Unit, onClear: () -> Unit
) {
    val clock = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA) }
    Disclosure("提醒运行记录") {
        Text("最近 30 次提醒。提交给系统不代表手机已实际响铃。", fontSize = 12.sp)
        if (events.isEmpty()) Text("暂无提醒记录")
        val groups = remember(events) { events.groupBy { it.instance } }
        for (rows in groups.values) {
            val last = rows.first()
            val name = if (hidden) null else tasks.firstOrNull { it.id == last.taskId }?.title
            val missing = rows.missingBroadcast(System.currentTimeMillis())
            val title = (name ?: "事项提醒") + " · " + clock.format(Date(last.planned)) + " · v" + last.version
            key(last.instance) {
                if (missing) {
                    Text("⚠ 提醒异常 · 暂未收到系统广播", color = BrandAmber)
                    TextButton(onClick = onCheck) { Text("前往检查") }
                }
                Disclosure(title) {
                    for (step in listOf("创建","调度","广播","校验","响铃","通知","操作")) {
                        val matches = rows.filter { it.stage == step }.asReversed()
                        if (matches.isEmpty()) Text("○ " + step + " · 暂无记录", fontSize = 12.sp)
                        matches.forEach { event ->
                            val bad = event.result.contains("失败") || event.result.startsWith("未调度") ||
                                event.result.startsWith("播放器未启动") || event.result.contains("静音") ||
                                event.result.startsWith("无法") || (step == "校验" && event.result != "有效")
                            Text((if (bad) "⚠ " else "✓ ") + step + " · " + clock.format(Date(event.happened)) +
                                " · " + event.result, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        TextButton(onClick = onClear) { Text("清空提醒诊断") }
    }
}
