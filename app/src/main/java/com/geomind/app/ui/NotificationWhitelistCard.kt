package com.geomind.app.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.MonitoredAppDescriptor
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.availableConversationTitles
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import com.geomind.app.ui.theme.BrandRed
import com.geomind.app.ui.theme.BrandRedSoft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val monitoredGroups = listOf(
    AppGroup.SOCIAL_GROUP,
    AppGroup.SHOPPING_DELIVERY,
    AppGroup.CAMPUS_STUDY,
    AppGroup.BILL_LIFE
)

private data class InstalledAppOption(
    val packageName: String,
    val label: String
)

private fun queryLaunchableInstalledApps(
    context: Context,
    excludePackages: Set<String>
): List<InstalledAppOption> {
    val pm = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrDefault(emptyList())
    val seen = LinkedHashMap<String, InstalledAppOption>()
    for (info in resolved) {
        val pkg = info.activityInfo?.packageName ?: continue
        if (pkg == context.packageName || pkg in excludePackages || pkg in seen) continue
        val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault("")
            .ifEmpty { pkg }
        seen[pkg] = InstalledAppOption(packageName = pkg, label = label)
    }
    return seen.values.sortedBy { it.label.lowercase() }
}

@Composable
internal fun RotatingChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "whitelist_chevron_rotation"
    )
    Icon(
        imageVector = Icons.Rounded.KeyboardArrowDown,
        contentDescription = if (expanded) "收起" else "展开",
        tint = if (expanded) BrandBlue else Color(0xFF64748B),
        modifier = modifier
            .size(18.dp)
            .rotate(rotation)
    )
}

@Composable
private fun CountBadge(
    text: String,
    active: Boolean
) {
    Surface(
        color = if (active) BrandGreenSoft else Color(0xFFE2E8F0),
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = text,
            color = if (active) BrandGreen else Color(0xFF475569),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
internal fun NotificationWhitelistCard(
    config: NotificationWhitelistConfig,
    onRemoved: (String, com.geomind.app.engine.FollowedConversation) -> Unit,
    update: ((NotificationWhitelistConfig) -> NotificationWhitelistConfig) -> Unit
) {
    val context = LocalContext.current
    val observedTitlesMap by NotificationCaptureStore.observedDialogTitles.collectAsState()
    var expandedGroups by remember { mutableStateOf(setOf(AppGroup.SOCIAL_GROUP)) }
    var expandedApps by remember { mutableStateOf(emptySet<String>()) }
    var activePickerGroup by remember { mutableStateOf<AppGroup?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("通知感知与 App 白名单", color = Color(0xFF475569), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        // 全局总开关卡片
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("允许通知栏事务感知", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(
                            "未获准的对话不读取正文。仅在内存中暂存候选标题，不存正文。",
                            fontSize = 11.sp,
                            color = Color(0xFF64748B)
                        )
                    }
                    Switch(
                        checked = config.masterListenEnabled,
                        onCheckedChange = { enabled -> update { it.copy(masterListenEnabled = enabled) } },
                        modifier = Modifier.semantics { contentDescription = "允许通知栏事务感知" }
                    )
                }
                if (!config.masterListenEnabled) {
                    Text("感知已暂停，已保留 App 和对话框监听配置。", color = Color(0xFF92400E), fontSize = 12.sp)
                }
            }
        }

        // 第一级折叠：各 App 分类分组卡片（计数徽章 + 旋转箭头 + 严格联动的分组总开关）
        monitoredGroups.forEach { group ->
            val apps = config.appsInGroup(group)
            val enabledCount = apps.count { it.id in config.enabledAppIds }
            val groupOn = enabledCount > 0
            val groupExpanded = group in expandedGroups

            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    expandedGroups = if (groupExpanded) expandedGroups - group else expandedGroups + group
                                }
                                .semantics {
                                    contentDescription = if (groupExpanded) "收起${group.label}" else "展开${group.label}"
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(group.displayTitle, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            CountBadge(text = "$enabledCount/${apps.size}", active = groupOn)
                            RotatingChevron(expanded = groupExpanded)
                        }
                        Switch(
                            checked = groupOn,
                            onCheckedChange = { checked ->
                                update { it.withGroupToggled(group, checked) }
                            },
                            modifier = Modifier.semantics { contentDescription = "批量启停${group.label}" }
                        )
                    }

                    if (groupExpanded) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = Color(0xFFF1F5F9))

                        if (!groupOn) {
                            Text(
                                text = "当前已全部关闭（默认保护隐私，未勾选 App 零正文读取、零日志）",
                                fontSize = 11.sp,
                                color = Color(0xFF64748B),
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }

                        apps.forEachIndexed { index, app ->
                            key(app.id) {
                                val isEnabled = app.id in config.enabledAppIds
                                val isAppExpanded = app.id in expandedApps
                                val activeDialogs = config.conversationsForApp(app.id)
                                val observedForApp = observedTitlesMap[app.id].orEmpty()
                                val pendingDialogs = availableConversationTitles(observedForApp, activeDialogs)
                                val isCustomApp = app.id.startsWith("custom:")

                                AppDialogRowBlock(
                                    app = app,
                                    enabled = isEnabled,
                                    expanded = isAppExpanded,
                                    isCustomApp = isCustomApp,
                                    wholeApp = app.id !in config.appConversations &&
                                        FollowedChatApp.entries.none { it.appId == app.id } && activeDialogs.isEmpty(),
                                    activeDialogs = activeDialogs,
                                    pendingDialogs = pendingDialogs,
                                    onToggleApp = {
                                        val nextEnabled = !isEnabled
                                        update { current ->
                                            current.copy(
                                                enabledAppIds = if (nextEnabled) {
                                                    current.enabledAppIds + app.id
                                                } else {
                                                    current.enabledAppIds - app.id
                                                }
                                            )
                                        }
                                        if (nextEnabled) {
                                            expandedApps = expandedApps + app.id
                                        }
                                    },
                                    onToggleExpand = {
                                        val next = !isAppExpanded
                                        expandedApps = if (next) expandedApps + app.id else expandedApps - app.id
                                        if (next) {
                                            NotificationCaptureStore.mergeActiveTitlesForApp(context, app.id, app.packages)
                                        }
                                    },
                                    onRefreshPending = {
                                        NotificationCaptureStore.mergeActiveTitlesForApp(context, app.id, app.packages)
                                    },
                                    onAddDialog = { entry ->
                                        update { current ->
                                            val nextSet = current.conversationsForApp(app.id) + entry
                                            current.withAppConversations(app.id, nextSet)
                                                .copy(enabledAppIds = current.enabledAppIds + app.id)
                                        }
                                    },
                                    onRemoveDialog = { entry ->
                                        update { current ->
                                            val nextSet = current.conversationsForApp(app.id) - entry
                                            current.withAppConversations(app.id, nextSet)
                                        }
                                        if (entry.match == ConversationMatch.EXACT) {
                                            NotificationCaptureStore.recordObservedDialogTitle(context, app.id, entry.name)
                                        }
                                        onRemoved(app.id, entry)
                                    },
                                    onRemoveCustomApp = if (isCustomApp) {
                                        {
                                            val pkg = app.packages.firstOrNull()
                                            if (pkg != null) {
                                                expandedApps = expandedApps - app.id
                                                update { it.withCustomAppRemoved(pkg) }
                                            }
                                        }
                                    } else {
                                        null
                                    }
                                )

                                if (index < apps.lastIndex) {
                                    HorizontalDivider(color = Color(0xFFF1F5F9))
                                }
                            }
                        }

                        // 分组底部：「+ 添加其他已安装 App」入口
                        Spacer(Modifier.height(10.dp))
                        val showPicker = activePickerGroup == group
                        OutlinedButton(
                            onClick = { activePickerGroup = if (showPicker) null else group },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (showPicker) BrandBlue else Color(0xFFCBD5E1)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (showPicker) BrandBlueSoft else Color(0xFFF8FAFC),
                                contentColor = BrandBlue
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RotatingChevron(showPicker)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (showPicker) "收起添加 App" else "添加其他已安装 App",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        if (showPicker) {
                            InstalledAppPickerPanel(
                                group = group,
                                existingPackages = config.allApps().flatMap { it.packages }.toSet(),
                                onSelectApp = { installed ->
                                    val custom = CustomMonitoredApp(
                                        packageName = installed.packageName,
                                        displayName = installed.label,
                                        group = group
                                    )
                                    update { it.withCustomAppAdded(custom, autoEnable = true) }
                                    expandedApps = expandedApps + custom.id
                                    activePickerGroup = null
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppDialogRowBlock(
    app: MonitoredAppDescriptor,
    enabled: Boolean,
    expanded: Boolean,
    isCustomApp: Boolean,
    wholeApp: Boolean,
    activeDialogs: Set<FollowedConversation>,
    pendingDialogs: List<String>,
    onToggleApp: () -> Unit,
    onToggleExpand: () -> Unit,
    onRefreshPending: () -> Unit,
    onAddDialog: (FollowedConversation) -> Unit,
    onRemoveDialog: (FollowedConversation) -> Unit,
    onRemoveCustomApp: (() -> Unit)?
) {
    var activeExpanded by remember(app.id) { mutableStateOf(true) }
    var pendingExpanded by remember(app.id) { mutableStateOf(pendingDialogs.isNotEmpty()) }
    var manualInput by remember(app.id) { mutableStateOf("") }
    var matchMode by remember(app.id) { mutableStateOf(ConversationMatch.EXACT) }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        // 第二级：单个 App 行（Checkbox + 名称/摘要 + 「对话框」旋转箭头按钮）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onToggleApp)
                    .semantics { contentDescription = "启停${app.displayName}感知" },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = enabled,
                    onCheckedChange = { onToggleApp() }
                )
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = app.displayName,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isCustomApp && onRemoveCustomApp != null) {
                            Text(
                                text = "删除",
                                fontSize = 11.sp,
                                color = BrandRed,
                                modifier = Modifier.clickable(onClick = onRemoveCustomApp)
                            )
                        }
                    }
                    if (app.id == "wechat") Text("请确认微信已开启「通知显示消息详情」并允许微信后台运行", fontSize = 11.sp)
                    Text(
                        text = when {
                            !enabled -> "已关闭 · 待选 ${pendingDialogs.size} 个"
                            wholeApp -> "整 App 监听 · 加入对话后仅监听所选"
                            activeDialogs.isEmpty() -> "未加入对话，不读取正文"
                            else -> "已设 ${activeDialogs.size} 条规则 · 待选 ${pendingDialogs.size} 个"
                        },
                        fontSize = 11.sp,
                        color = Color(0xFF64748B)
                    )
                }
            }

            Surface(
                color = if (expanded) BrandBlueSoft else Color(0xFFF8FAFC),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, if (expanded) BrandBlue.copy(alpha = 0.4f) else Color(0xFFE2E8F0)),
                modifier = Modifier
                    .clickable(onClick = onToggleExpand)
                    .semantics { contentDescription = "展开或收起${app.displayName}对话框列表" }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "对话框",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (expanded) BrandBlue else Color(0xFF475569)
                    )
                    RotatingChevron(expanded = expanded)
                }
            }
        }

        // 第三级：展开单个 App 后的两个独立二级折叠分组
        if (expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 10.dp, top = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(Color(0xFFDBEAFE), RoundedCornerShape(2.dp))
                )
                Spacer(Modifier.width(10.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 子分组 1：已加入监听的对话框 (N)
                    Surface(
                        color = Color(0xFFF8FAFC),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { activeExpanded = !activeExpanded },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("已加入监听的对话框", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    CountBadge(text = "${activeDialogs.size}", active = activeDialogs.isNotEmpty())
                                }
                                RotatingChevron(expanded = activeExpanded)
                            }

                            if (activeExpanded) {
                                if (activeDialogs.isEmpty()) {
                                    Text(
                                        text = "暂未加入任何对话框，可从下方一键加入或手动输入",
                                        fontSize = 11.sp,
                                        color = Color(0xFF64748B)
                                    )
                                } else {
                                    activeDialogs.sortedBy { it.name }.forEach { entry ->
                                        Surface(
                                            color = Color.White,
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(entry.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                    Text(
                                                        text = if (entry.match == ConversationMatch.KEYWORD) "关键词匹配" else "精确对话框名称",
                                                        fontSize = 10.sp,
                                                        color = Color(0xFF64748B)
                                                    )
                                                }
                                                Surface(
                                                    color = BrandRedSoft,
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier
                                                        .clickable { onRemoveDialog(entry) }
                                                        .semantics { contentDescription = "移出对话框 ${entry.name}" }
                                                ) {
                                                    Text(
                                                        text = "移出",
                                                        color = BrandRed,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // 底部手动添加对话框名称/关键词
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(
                                        selected = matchMode == ConversationMatch.EXACT,
                                        onClick = { matchMode = ConversationMatch.EXACT },
                                        label = { Text("完整名称", fontSize = 11.sp) }
                                    )
                                    FilterChip(
                                        selected = matchMode == ConversationMatch.KEYWORD,
                                        onClick = { matchMode = ConversationMatch.KEYWORD },
                                        label = { Text("关键词", fontSize = 11.sp) }
                                    )
                                }
                                if (matchMode == ConversationMatch.KEYWORD) {
                                    Text("允许标题包含此词的对话；已移出的对话需按完整名称重新加入。", fontSize = 11.sp)
                                }
                                val cleanedManual = if (matchMode == ConversationMatch.EXACT) {
                                    cleanConversationTitle(manualInput)
                                } else {
                                    manualInput.trim()
                                }
                                val candidateEntry = FollowedConversation(cleanedManual, matchMode)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = manualInput,
                                        onValueChange = { manualInput = it },
                                        placeholder = { Text("手动输入群名或联系人名称…", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        enabled = cleanedManual.isNotEmpty() && candidateEntry !in activeDialogs,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        onClick = {
                                            onAddDialog(candidateEntry)
                                            manualInput = ""
                                        }
                                    ) {
                                        Text("+ 添加", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 子分组 2：待加入监听的对话框 (M)
                    Surface(
                        color = Color(0xFFF8FAFC),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { pendingExpanded = !pendingExpanded },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("待加入监听的对话框", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    CountBadge(text = "${pendingDialogs.size}", active = false)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = onRefreshPending,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                    ) {
                                        Text("刷新", fontSize = 11.sp)
                                    }
                                    RotatingChevron(expanded = pendingExpanded)
                                }
                            }

                            if (pendingExpanded) {
                                if (pendingDialogs.isEmpty()) {
                                    Text(
                                        text = "暂无新的未加入对话框（收到通知后将自动出现在此，仅记录标题）",
                                        fontSize = 11.sp,
                                        color = Color(0xFF64748B)
                                    )
                                } else {
                                    pendingDialogs.forEach { title ->
                                        Surface(
                                            color = Color.White,
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                    Text(
                                                        text = "通知栏已发现 · 未存正文",
                                                        fontSize = 10.sp,
                                                        color = Color(0xFF64748B)
                                                    )
                                                }
                                                Surface(
                                                    color = BrandBlueSoft,
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier
                                                        .clickable {
                                                            onAddDialog(FollowedConversation(title, ConversationMatch.EXACT))
                                                        }
                                                        .semantics { contentDescription = "加入监听对话框 $title" }
                                                ) {
                                                    Text(
                                                        text = "+ 加入",
                                                        color = BrandBlue,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                                    )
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
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledAppPickerPanel(
    group: AppGroup,
    existingPackages: Set<String>,
    onSelectApp: (InstalledAppOption) -> Unit
) {
    val context = LocalContext.current
    var query by remember(group) { mutableStateOf("") }
    var installedApps by remember(group, existingPackages) { mutableStateOf<List<InstalledAppOption>>(emptyList()) }
    var loaded by remember(group, existingPackages) { mutableStateOf(false) }

    LaunchedEffect(group, existingPackages) {
        installedApps = withContext(Dispatchers.IO) {
            queryLaunchableInstalledApps(context, existingPackages)
        }
        loaded = true
    }

    val filtered = remember(installedApps, query) {
        val kw = query.trim()
        if (kw.isEmpty()) installedApps.take(18)
        else installedApps.filter {
            it.label.contains(kw, ignoreCase = true) || it.packageName.contains(kw, ignoreCase = true)
        }.take(18)
    }

    Surface(
        color = Color(0xFFF8FAFC),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "从本机已安装 App 中选择加入「${group.label}」（通用四字段提取，支持对话框级过滤）：",
                fontSize = 11.sp,
                color = Color(0xFF64748B)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索本机已安装 App 名称或包名…", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (!loaded) {
                Text("正在读取本机已安装应用列表…", fontSize = 11.sp, color = Color(0xFF64748B))
            } else if (filtered.isEmpty()) {
                Text("未找到匹配的已安装应用", fontSize = 11.sp, color = Color(0xFF64748B))
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    filtered.forEach { app ->
                        AssistChip(
                            onClick = { onSelectApp(app) },
                            label = { Text("+ ${app.label}", fontSize = 12.sp) }
                        )
                    }
                }
            }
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
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起正文" else "展开正文"); RotatingChevron(expanded) }
    }
}
