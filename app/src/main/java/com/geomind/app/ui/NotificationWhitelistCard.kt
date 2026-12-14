package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.availableConversationTitles
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.service.NotificationCaptureStore

private val monitoredGroups = listOf(
    AppGroup.SHOPPING_DELIVERY, AppGroup.CAMPUS_STUDY, AppGroup.SOCIAL_GROUP, AppGroup.BILL_LIFE
)

@Composable
internal fun NotificationWhitelistCard(
    config: NotificationWhitelistConfig,
    update: ((NotificationWhitelistConfig) -> NotificationWhitelistConfig) -> Unit
) {
    var expandedGroups by remember { mutableStateOf(emptySet<AppGroup>()) }
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("允许通知栏事务感知", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Switch(
                    checked = config.masterListenEnabled,
                    onCheckedChange = { enabled -> update { it.copy(masterListenEnabled = enabled) } },
                    modifier = Modifier.semantics { contentDescription = "允许通知栏事务感知" }
                )
            }
            if (!config.masterListenEnabled) {
                Text("感知已暂停，已保留 App 和关注名单配置。", color = Color(0xFF92400E), fontSize = 12.sp)
            }
            monitoredGroups.forEach { group ->
                val apps = MonitoredAppCatalog.allApps.filter { it.group == group }
                val ids = apps.map { it.id }.toSet()
                val enabledCount = ids.count { it in config.enabledAppIds }
                val expanded = group in expandedGroups
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(group.displayTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("已开 $enabledCount/${ids.size}", fontSize = 12.sp)
                    }
                    TriStateCheckbox(
                        state = when (enabledCount) {
                            0 -> ToggleableState.Off
                            ids.size -> ToggleableState.On
                            else -> ToggleableState.Indeterminate
                        },
                        onClick = {
                            update { current ->
                                val enabled = if (current.enabledAppIds.containsAll(ids)) {
                                    current.enabledAppIds - ids
                                } else {
                                    current.enabledAppIds + ids
                                }
                                current.copy(enabledAppIds = enabled)
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "批量启停${group.label}" }
                    )
                    TextButton(
                        onClick = { expandedGroups = if (expanded) expandedGroups - group else expandedGroups + group },
                        modifier = Modifier.semantics { contentDescription = if (expanded) "收起${group.label}" else "展开${group.label}" }
                    ) {
                        Text(if (expanded) "收起 ▴" else "展开 ▾", fontSize = 12.sp)
                    }
                }
                if (expanded) {
                    apps.forEach { app ->
                        val enabled = app.id in config.enabledAppIds
                        Row(
                            Modifier.fillMaxWidth().padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(app.displayName, Modifier.weight(1f), fontSize = 13.sp)
                            Switch(
                                checked = enabled,
                                onCheckedChange = { checked ->
                                    update { current ->
                                        current.copy(
                                            enabledAppIds = if (checked) current.enabledAppIds + app.id else current.enabledAppIds - app.id
                                        )
                                    }
                                },
                                modifier = Modifier.semantics { contentDescription = "启停${app.displayName}感知" }
                            )
                        }
                        val chatApp = FollowedChatApp.entries.firstOrNull { it.appId == app.id }
                        if (enabled && chatApp != null) {
                            key(chatApp) {
                                ConversationDrawer(chatApp, config.conversationsFor(chatApp)) { change ->
                                    update { current ->
                                        val next = change(current.conversationsFor(chatApp))
                                        current.copy(followedConversations = current.followedConversations + (chatApp to next))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationDrawer(
    app: FollowedChatApp,
    followed: Set<FollowedConversation>,
    update: ((Set<FollowedConversation>) -> Set<FollowedConversation>) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text("关注的 ${app.label} 群 / 联系人（已选 ${followed.size} 项） " + if (expanded) "▴" else "▾")
    }
    if (!expanded) return

    val connected by NotificationCaptureStore.isListenerConnected.collectAsState()
    var titles by remember(connected) { mutableStateOf(emptyList<String>()) }
    val candidates = availableConversationTitles(titles, followed)
    var name by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(ConversationMatch.EXACT) }
    val cleanName = if (mode == ConversationMatch.EXACT) cleanConversationTitle(name) else name.trim()
    val manualEntry = FollowedConversation(cleanName, mode)

    Column(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("已关注", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        if (followed.isEmpty()) {
            Text("尚未选择关注群或联系人。添加后才会感知匹配的消息。", fontSize = 12.sp)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                followed.sortedBy { it.name }.forEach { entry ->
                    val label = entry.name + if (entry.match == ConversationMatch.KEYWORD) "（关键词）" else ""
                    FilterChip(
                        selected = true,
                        onClick = { update { it - entry } },
                        label = { Text("$label ×") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFDCFCE7),
                            selectedLabelColor = Color(0xFF166534)
                        ),
                        modifier = Modifier.semantics { contentDescription = "移除关注 $label" }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("从通知栏发现", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            TextButton(onClick = { titles = NotificationCaptureStore.currentConversationTitles(app) }) {
                Text("刷新通知栏")
            }
        }
        if (candidates.isEmpty()) {
            Text("当前通知栏暂无可添加的群或联系人，可手动添加。", fontSize = 12.sp)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                candidates.forEach { title ->
                    AssistChip(
                        onClick = { update { it + FollowedConversation(title, ConversationMatch.EXACT) } },
                        label = { Text("+ $title") },
                        modifier = Modifier.semantics { contentDescription = "关注 $title" }
                    )
                }
            }
        }
        Text("手动添加", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(mode == ConversationMatch.EXACT, { mode = ConversationMatch.EXACT }, { Text("完整名称") })
            FilterChip(mode == ConversationMatch.KEYWORD, { mode = ConversationMatch.KEYWORD }, { Text("关键词") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.weight(1f),
                label = { Text("群名或联系人") },
                singleLine = true
            )
            Button(enabled = cleanName.isNotEmpty() && manualEntry !in followed, onClick = {
                update { it + manualEntry }
                name = ""
            }) { Text("添加") }
        }
    }
}

@Composable
internal fun ExpandableNotificationBody(body: String) {
    var expanded by remember(body) { mutableStateOf(false) }
    var hasMore by remember(body) { mutableStateOf(false) }
    Text(
        body,
        fontSize = 13.sp,
        maxLines = if (expanded) Int.MAX_VALUE else 4,
        overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) hasMore = it.didOverflowHeight }
    )
    if (hasMore || expanded) {
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起正文" else "展开正文") }
    }
}
