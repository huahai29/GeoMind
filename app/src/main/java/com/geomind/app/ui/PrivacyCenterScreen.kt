package com.geomind.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationSourceMetrics
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandRed

@Composable
internal fun PrivacyCenterScreen(
    onManualImport: () -> Unit,
    diagnostics: com.geomind.app.viewmodel.DiagnosticActions,
    flowDiagnostics: com.geomind.app.viewmodel.TraceActions,
    lockEnabled: Boolean,
    onChangeLock: (Boolean) -> Unit,
    whitelistConfig: NotificationWhitelistConfig,
    notificationMetrics: List<NotificationSourceMetrics>,
    notificationRelay: String?,
    onEnableRelay: ((String?) -> Unit) -> Unit,
    onConfigureRelay: (String, String, (String?) -> Unit) -> Unit,
    onDisableRelay: () -> Unit,
    logs: List<CaptureLogEntity>,
    tasks: List<TaskEntity>,
    traces: List<com.geomind.app.data.ReminderTrace>,
    onClearAudit: () -> Unit,
    onClearTraces: () -> Unit,
    onRemoved: (String, com.geomind.app.engine.FollowedConversation) -> Unit,
    onUpdateWhitelist: ((NotificationWhitelistConfig) -> NotificationWhitelistConfig) -> Unit,
    onClearMetrics: () -> Unit,
    onRescheduleReminders: () -> Unit,
    onClearAll: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val connecting by NotificationCaptureStore.connecting.collectAsState()
    val reconnect by NotificationCaptureStore.needsReconnect.collectAsState()
    val notifEnabled by NotificationCaptureStore.hasSystemAccess.collectAsState()
    var permissions by remember(context) { mutableStateOf(TaskReminderScheduler.capabilities(context)) }
    DisposableEffect(lifecycleOwner, context) {
        // Lifecycle 注册后若已在前台也会收到 ON_RESUME，即进入 Tab 3 和返回均检查。
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                NotificationCaptureStore.requestConnection(context)
                val previous = permissions
                permissions = TaskReminderScheduler.capabilities(context)
                if (permissions.exact != previous.exact) onRescheduleReminders()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val reminderEnabled = permissions.canPost && permissions.sound
    val fullScreenAlarmAllowed = permissions.fullScreen
    val exactAlarmAllowed = permissions.exact
    val connected by NotificationCaptureStore.isListenerConnected.collectAsState()
    val grants = listOf(notifEnabled, reminderEnabled, fullScreenAlarmAllowed, exactAlarmAllowed)
    val ready = permissionsReady(grants, connected)
    var hidden by remember(lockEnabled) { mutableStateOf(com.geomind.app.PrivacySettings.hidden(context)) }
    var confirm by remember { mutableStateOf<ClearTarget?>(null) }
    confirm?.let { selection ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("清空${selection.label}？") },
            text = { Text(selection.warning) },
            confirmButton = { TextButton(onClick = {
                confirm = null
                when (selection) {
                    ClearTarget.ALL -> onClearAll()
                    ClearTarget.REMINDERS -> onClearTraces()
                    ClearTarget.PRIVACY -> onClearMetrics()
                    ClearTarget.AUDIT -> onClearAudit()
                }
            }) { Text("确认清空", color = BrandRed) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            key(grants, connected, reconnect) {
                Disclosure(if (ready) "系统权限已全部就绪（4/4）" else
                "系统权限（" + grants.count { it } + "/4）" + if (!connected) " · 监听未连接" else "",
                    initiallyOpen = !ready, ready = ready) {
                    val attempt by NotificationCaptureStore.attempt.collectAsState()
                    Text("通知监听服务  " + when {
                        connected -> "已连接"
                        connecting -> "正在恢复连接（第 $attempt 次）"
                        else -> "未连接"
                    })
                    Text("消息感知  " + if (whitelistConfig.masterListenEnabled) "已开启" else "已关闭")
                    if (notifEnabled && !connected && whitelistConfig.masterListenEnabled) {
                        TextButton(onClick = { NotificationCaptureStore.requestConnection(context, manual = true) }) {
                            Text("重新连接通知监听")
                        }
                    }
                    if (notifEnabled && !connected && reconnect) {
                        Text("15 秒内未收到系统连接回调。若刚清理后台，请点「去管理」关闭并重新开启知途通知使用权。可在应用详情检查自启动、允许后台活动及电池限制。", color = BrandAmber)
                        Row {
                            TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null))) }) { Text("应用详情") }
                            TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("电池管理") }
                        }
                        TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                            Text("去管理")
                        }
                    }
                    PermissionRow(
                        title = "通知使用权",
                        granted = notifEnabled,
                        status = if (notifEnabled) "已授权" else "未授权，不会接收通知",
                        onAction = {
                            context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                    )
                    HorizontalDivider()
                    PermissionRow(
                        title = "本应用的提醒通知与铃声",
                        granted = reminderEnabled,
                        status = when {
                            !permissions.notifications -> "通知总开关已关闭"
                            !permissions.channel -> "闹钟通知渠道已关闭"
                            !permissions.sound -> "闹钟渠道静音或重要程度过低"
                            else -> "通知与渠道铃声已开启 ✓"
                        },
                        onAction = {
                            val manageReminder = Intent(
                                if (permissions.notifications) {
                                    Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                                } else {
                                    Settings.ACTION_APP_NOTIFICATION_SETTINGS
                                }
                            ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, TaskReminderScheduler.CHANNEL_REMINDER)
                            context.openSystemSettings(manageReminder)
                        }
                    )
                    HorizontalDivider()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        PermissionRow(
                            title = "锁屏全屏闹钟",
                            granted = fullScreenAlarmAllowed,
                            status = if (fullScreenAlarmAllowed) "已授权 ✓" else "不影响精确调度，到点可通过闹钟通知提醒",
                            onAction = {
                                val settingsIntent = Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                context.openSystemSettings(settingsIntent)
                            }
                        )
                    } else {
                        PermissionRow("锁屏全屏闹钟", true, "此版本无需单独授权", null)
                    }
                    HorizontalDivider()
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        PermissionRow("Android 精确闹钟权限", true, "此版本无需单独授权", null)
                    } else PermissionRow(
                        title = "Android 精确闹钟权限（防漏定时提醒）",
                        granted = exactAlarmAllowed,
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                context.openSystemSettings(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.fromParts("package", context.packageName, null))
                                )
                            }
                        }
                    )
                }
            }
        }
        item { TextButton(onClick = onManualImport) { Text("无法核验会话？粘贴文本或导入截图") } }
        item { NotificationWhitelistCard(whitelistConfig, onRemoved, onUpdateWhitelist) }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("智能解析与隐私保护", fontWeight = FontWeight.Bold)
                    if (com.geomind.app.BuildConfig.DEBUG) LocalAssistControls()
                    NotificationRelayCard(notificationRelay, onEnableRelay, onConfigureRelay, onDisableRelay)
                    HorizontalDivider()
                    ToggleRow("应用锁", lockEnabled, onChangeLock)
                    if (lockEnabled) Text("应用锁已隐藏提醒详情，返回应用时需要身份验证", fontSize = 12.sp)
                    else ToggleRow("隐藏提醒详情", hidden) {
                        com.geomind.app.PrivacySettings.setHidden(context, it)
                        hidden = it
                    }
                }
            }
        }
        item {
            Text("合规说明与实测诊断", fontWeight = FontWeight.SemiBold, color = Color(0xFF475569), fontSize = 13.sp)
        }
        if (com.geomind.app.BuildConfig.ENABLE_DIAGNOSTICS) {
            item(key = "performance") { DiagnosticCenter(diagnostics) }
            if (com.geomind.app.BuildConfig.DEBUG) item(key = "flow-trace") { FlowDiagnosticCenter(flowDiagnostics) }
        }
        item { PrivacyRecords { confirm = ClearTarget.PRIVACY } }
        item {
            ReminderRecords(traces, tasks, hidden, onCheck = {
                context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
            }, onClear = { confirm = ClearTarget.REMINDERS })
        }
        item {
            Disclosure("隐私边界与数据存储说明") {
                Text("事项、地点、变更历史、待核对消息和审计日志保存在本机，数据库未单独加密。已确认事项可能保留原文和取件码。")
                Text("QQ、微信和钉钉只处理明确授权的系统会话，不按群名或关键词放行。部分应用或旧版 Android 不提供可核验会话，可手动粘贴或导入截图。其他应用可按 App 授权，加入会话后仅监听所选；移出最后一条不恢复整 App 接收。候选资料仅暂存内存。")
                Text("截图在本机识字。云解析需另行授权。高德授权后地图、定位和路网查询可能发送位置与路线坐标。")
            }
        }
        item {
            Disclosure("实测诊断与解析审计 · ${logs.size} 条") {
                RelayDiagnostics(onEnableRelay, onConfigureRelay)
                Text("当前设备 · " + NotificationCaptureStore.currentDeviceLabel, fontSize = 12.sp)
                notificationMetrics.forEach { m ->
                    Text("• ${m.sourceName} · 完整正文 ${m.completeBodyCount}/${m.receivedCount} · 空壳 ${m.emptyShellCount} · 残缺 ${m.truncatedCount} · 平均 ${m.avgLatencyMs}ms · 队列满 ${m.queueFullCount}", fontSize = 12.sp)
                }
                logs.groupingBy { Triple(it.sourcePkg, it.routeLayer, it.userAction) }.eachCount().forEach { (key, count) ->
                    Text("[${key.second}] ${key.first} · ${key.third.name} · $count 条", fontSize = 12.sp)
                }
                TextButton(onClick = { confirm = ClearTarget.AUDIT }) { Text("清空解析审计") }
            }
        }
        item {
            Disclosure("后台提醒设置与排查") {
                Text(backgroundGuide(Build.MANUFACTURER), fontSize = 13.sp)
                Text("系统设置中强行停止应用后闹钟无法触发。各机型设置名称可能不同。", color = BrandAmber, fontSize = 12.sp)
                Row {
                    TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) {
                        Text("忽略电池优化")
                    }
                    TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null))) }) { Text("应用详情设置") }
                }
            }
        }
        item {
            OutlinedButton(onClick = { confirm = ClearTarget.ALL }, modifier = Modifier.fillMaxWidth()) {
                Text("清空本机全部数据", color = BrandRed)
            }
        }
    }
}
