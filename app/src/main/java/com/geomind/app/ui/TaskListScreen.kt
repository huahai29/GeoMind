package com.geomind.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.HomeOpportunity
import com.geomind.app.engine.PreparationKey
import com.geomind.app.engine.TaskAppGroupClassifier
import com.geomind.app.engine.deadlineGroup
import com.geomind.app.service.IncompleteNotificationCard
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandGreen

@Composable
internal fun TaskListScreen(
    opportunity: HomeOpportunity?,
    onPreparation: (PreparationKey?) -> Unit,
    tasks: List<TaskEntity>,
    pendingReminderIds: Set<Long>,
    revisions: List<TaskRevisionEntity>,
    incompleteNotifications: List<IncompleteNotificationCard>,
    formatTime: (Long?) -> String,
    onToggleComplete: (TaskEntity) -> Unit,
    onEdit: (TaskEntity) -> Unit,
    onDelete: (TaskEntity) -> Unit,
    onOpenImport: () -> Unit,
    onPickScreenshots: () -> Unit,
    onDismissIncomplete: (Long) -> Unit
) {
    var selectedFilter by remember { mutableStateOf("ACTIVE") }
    var collapsedGroups by remember { mutableStateOf(setOf<AppGroup>()) }
    val activeTasks = remember(tasks) { tasks.filter { !it.isCompleted } }
    val activeCount = activeTasks.size
    val resolvedCount = tasks.count { it.isCompleted }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    val filtered = remember(tasks, selectedFilter, now) {
        when (selectedFilter) {
            "DATED" -> activeTasks.filter { it.deadlineMillis != null }
            "OVERDUE", "URGENT", "WEEK", "FUTURE" -> activeTasks.filter { deadlineGroup(it.deadlineMillis, now) == selectedFilter }
            "PLACE" -> tasks.filter { !it.isCompleted && it.placeKeyword != null }
            "DONE" -> tasks.filter { it.isCompleted }
            else -> tasks.filter { !it.isCompleted }
        }
    }
    val groupedByApp = remember(activeTasks) {
        AppGroup.entries.mapNotNull { group ->
            val items = activeTasks.filter { TaskAppGroupClassifier.classify(it) == group }
            if (items.isEmpty()) null else group to items
        }
    }
    var revisionsExpanded by rememberSaveable { mutableStateOf(false) }
    val urgentCount = tasks.count { !it.isCompleted && it.deadlineMillis != null }

    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 防漏横条
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = BrandBlueSoft),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "防漏守护中 · $urgentCount 项带截止时间",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1E3A8A),
                            fontSize = 14.sp
                        )
                        Text(
                            text = "可批量选最多 9 张截屏端侧离线识字，或直接分享图片到知途",
                            fontSize = 12.sp,
                            color = Color(0xFF3B82F6)
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = onPickScreenshots) {
                            Text("选截屏(≤9)", fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = onOpenImport) {
                            Text("粘贴文本", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (selectedFilter == "ACTIVE" && opportunity != null) {
            item(key = "home_opportunity") {
                HomeOpportunityCard(opportunity, formatTime, onPreparation)
            }
        }

        // 残缺/被截断通知优雅引导补全卡片（绝不瞎编，一键打开原群或选截屏补全）
        if (incompleteNotifications.isNotEmpty()) {
            items(incompleteNotifications, key = { "incomplete_${it.id}" }) { card ->
                var showBody by remember(card.id) { mutableStateOf(false) }
                Card(
                    colors = CardDefaults.cardColors(containerColor = BrandAmberSoft),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = when {
                                card.truncated -> "${card.sourceLabel} 的通知正文被截断 · 待补全"
                                card.manualReview -> "${card.sourceLabel} 的通知需要人工核对"
                                card.hiddenMessages -> "${card.sourceLabel} 有折叠消息待补全"
                                else -> "${card.sourceLabel} 的通知待补全"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = BrandAmber
                        )
                        if (card.snippet.isNotBlank()) {
                            Text(
                                text = card.snippet, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                fontSize = 12.sp, color = Color(0xFF78350F)
                            )
                            TextButton(onClick = { showBody = true }) { Text("查看通知正文") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (card.contentIntent != null) {
                                OutlinedButton(onClick = {
                                    runCatching { card.contentIntent.send() }
                                }) {
                                    Text("打开原消息", fontSize = 11.sp)
                                }
                            }
                            Button(onClick = onPickScreenshots) {
                                Text("截屏补全", fontSize = 11.sp)
                            }
                            TextButton(onClick = { onDismissIncomplete(card.id) }) {
                                Text("忽略", fontSize = 11.sp)
                            }
                        }
                        TextButton(onClick = onOpenImport) { Text("粘贴原文补全", fontSize = 11.sp) }
                    }
                }
                if (showBody) {
                    AlertDialog(
                        onDismissRequest = { showBody = false },
                        title = { Text(if (card.truncated || card.hiddenMessages) "通知正文 · 待补全" else "通知正文") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                ExpandableNotificationBody(card.snippet)
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showBody = false }) { Text("关闭") }
                        }
                    )
                }
            }
        }

        // 筛选条（含 Phase 3B「按 App 分组」5 组折叠视角）
        item {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "ACTIVE" to "待办中 ($activeCount)",
                    "APP_GROUP" to "按 App 分组",
                    "DATED" to "有截止时间",
                    "OVERDUE" to "已逾期",
                    "URGENT" to "24 小时内",
                    "WEEK" to "1 至 7 天",
                    "FUTURE" to "7 天后",
                    "PLACE" to "带顺路地点",
                    "DONE" to "📂 已解决 ($resolvedCount)"
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = selectedFilter == key,
                        onClick = { selectedFilter = key },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }
        }

        if (selectedFilter == "APP_GROUP") {
            groupedByApp.forEach { (group, groupTasks) ->
                val isCollapsed = group in collapsedGroups
                item(key = "group_header_${group.name}") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF1F5F9)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                collapsedGroups = if (isCollapsed) collapsedGroups - group else collapsedGroups + group
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${group.displayTitle}（${groupTasks.size}）",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = Color(0xFF0F172A)
                            )
                            Text(
                                text = if (isCollapsed) "展开 ▾" else "收起 ▴",
                                fontSize = 11.sp,
                                color = BrandBlue
                            )
                        }
                    }
                }
                if (!isCollapsed) {
                    items(groupTasks, key = { "grp_${group.name}_${it.id}" }) { task ->
                        TaskCard(
                            task = task,
                            pendingReminder = task.id in pendingReminderIds,
                            formatTime = formatTime,
                            onToggle = { onToggleComplete(task) },
                            onEdit = { onEdit(task) },
                            onDelete = { onDelete(task) }
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { "task_${it.id}" }) { task ->
                TaskCard(
                    task = task,
                    pendingReminder = task.id in pendingReminderIds,
                    formatTime = formatTime,
                    onToggle = { onToggleComplete(task) },
                    onEdit = { onEdit(task) },
                    onDelete = { onDelete(task) }
                )
            }
        }

        // 最近变更历史记录卡片
        if (revisions.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { revisionsExpanded = !revisionsExpanded },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = BrandBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "最近变更审计记录（已撤旧闹钟）",
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(if (revisionsExpanded) "收起" else "展开", color = BrandBlue, fontSize = 13.sp)
                }
            }
            items(if (revisionsExpanded) revisions.take(5) else emptyList(), key = { "revision_${it.id}" }) { rev ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "v${rev.version} · ${rev.changeSummary}",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = BrandBlue
                        )
                        Text(text = "旧：${rev.oldSnapshotJson}", fontSize = 11.sp, color = Color.Gray)
                        Text(text = "新：${rev.newSnapshotJson}", fontSize = 11.sp, color = BrandGreen)
                        Text(text = "证据[${rev.sourceApp}]：「${rev.evidenceQuote}」", fontSize = 11.sp, color = Color(0xFF475569))
                    }
                }
            }
        }

        item { Spacer(Modifier.height(72.dp)) }
    }
}
