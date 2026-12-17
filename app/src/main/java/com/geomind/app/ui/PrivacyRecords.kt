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
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.ui.theme.BrandBlue
import kotlinx.coroutines.delay
import com.geomind.app.service.missingBroadcast
import com.geomind.app.service.broadcastCheckAt
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import java.text.SimpleDateFormat
import java.util.*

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
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.CHINA) }
    Disclosure("隐私保护记录") {
        val counts by guard.counts.collectAsState()
        Row(Modifier.fillMaxWidth()) {
            listOf("已授权解析" to counts.authorized, "未授权拦截" to counts.blocked,
                "汇总跳过" to counts.summaries).forEach { (label, value) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(value.toString(), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = BrandBlue)
                    Text(label, fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider()
        listOf("未授权正文读取" to counts.unauthorizedReads, "未授权云端请求" to counts.unauthorizedSends)
            .forEach { (label, value) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(label, Modifier.weight(1f), fontSize = 13.sp)
                    Text("$value 次", color = if (value == 0) BrandGreen else BrandAmber,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("诊断模式", Modifier.weight(1f))
            Switch(counts.diagnostic, guard::diagnostics)
        }
        if (counts.diagnostic) {
            Text("只保留开启后最近 30 条处理结果，关闭后清除明细。", fontSize = 12.sp)
            if (counts.records.isEmpty()) Text("等待新通知…", fontSize = 12.sp)
            counts.records.forEach { row ->
                val pkg = row.fields.pkg
                val app = MonitoredAppCatalog.findByPackage(pkg)?.displayName ?: pkg
                Text("${clock.format(Date(row.time))} · $app · ${row.result}", fontSize = 12.sp)
            }
            val metadata = counts.records.filter {
                it.fields.pkg == "com.tencent.mm" || it.fields.pkg == "com.alibaba.android.rimet"
            }
            if (metadata.isNotEmpty()) {
                Disclosure("微信与钉钉 · 通知字段是否存在") {
                    metadata.forEach { row ->
                        val m = row.fields
                        val flags = listOf("汇总" to m.summary, "会话标题" to m.conversation, "标题" to m.title,
                            "大标题" to m.bigTitle, "会话样式标题" to m.styleConversation, "副标题" to m.subText)
                        Text("${clock.format(Date(row.time))} · ${m.pkg}", fontSize = 12.sp)
                        Text(flags.joinToString("  ") { it.first + if (it.second) "✓" else "–" }, fontSize = 11.sp)
                    }
                }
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
        // 页面停留期间也要在下一次到点后刷新；不用定时轮询 Room。
        var now by remember(groups) { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(groups) {
            for (checkAt in groups.values.mapNotNull { it.broadcastCheckAt() }.distinct().sorted()) {
                val wait = checkAt - System.currentTimeMillis()
                if (wait >= 0) delay(wait + 1_000)
                now = System.currentTimeMillis()
            }
        }
        for (rows in groups.values) {
            val last = rows.first()
            val name = last.displayTitle(hidden, tasks)
            val missing = rows.missingBroadcast(now)
            val title = "$name · ${clock.format(Date(last.planned))} · v${last.version}"
            key(last.instance) {
                HorizontalDivider()
                if (missing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("⚠ 提醒异常 · 暂未收到系统广播", Modifier.weight(1f), color = BrandAmber, fontSize = 13.sp)
                        TextButton(onClick = onCheck) { Text("前往检查") }
                    }
                }
                Disclosure(title, initiallyOpen = missing) {
                    for (step in reminderSteps) {
                        val matches = rows.filter { it.stage == step }.asReversed()
                        if (matches.isEmpty()) Text("○ $step · 暂无记录", fontSize = 12.sp)
                        matches.forEach { event ->
                            val bad = event.isProblem()
                            Row {
                                Text(if (bad) "⚠ " else "✓ ", color = if (bad) BrandAmber else BrandGreen)
                                Text("$step · ${clock.format(Date(event.happened))} · ${event.result}",
                                    fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        TextButton(onClick = onClear) { Text("清空提醒诊断") }
    }
}
