package com.geomind.app.ui

import android.app.AlarmManager
import android.app.NotificationManager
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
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
    val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    LaunchedEffect(context) { NotificationCaptureStore.requestConnection(context) }
    val reconnect by NotificationCaptureStore.needsReconnect.collectAsState()
    fun reminderSoundEnabled(): Boolean {
        val channel = notificationManager.getNotificationChannel(TaskReminderScheduler.CHANNEL_REMINDER)
        return notificationManager.areNotificationsEnabled() &&
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
            channel.sound != null
    }

    var fullScreenAlarmAllowed by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            notificationManager.canUseFullScreenIntent())
    }
    var reminderEnabled by remember { mutableStateOf(reminderSoundEnabled()) }
    var notifEnabled by remember {
        mutableStateOf(
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        )
    }
    var exactAlarmAllowed by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
            } else {
                true
            }
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reminderEnabled = reminderSoundEnabled()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    fullScreenAlarmAllowed = notificationManager.canUseFullScreenIntent()
                }
                notifEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                val nowExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
                } else {
                    true
                }
                if (nowExact != exactAlarmAllowed) {
                    exactAlarmAllowed = nowExact
                    onRescheduleReminders()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val connected by NotificationCaptureStore.isListenerConnected.collectAsState()
    val grants = listOf(notifEnabled, reminderEnabled, fullScreenAlarmAllowed, exactAlarmAllowed)
    val ready = permissionsReady(grants, connected)
    var hidden by remember(lockEnabled) { mutableStateOf(com.geomind.app.PrivacySettings.hidden(context)) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val allData = "本机全部数据"
    val privacyData = "隐私诊断"
    val alarmData = "提醒诊断"
    val auditData = "解析审计"
    confirm?.let { selection ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("清空" + selection + "？") },
            text = { Text(if (selection == allData)
                "将清除本机全部事项、地点、导入记录、白名单、云解析配置、历史和诊断记录，并撤销未触发的闹钟。此操作不可恢复。"
                else "仅删除" + selection + "记录，保留待办和已设置的闹钟。此操作不可恢复。") },
            confirmButton = { TextButton(onClick = {
                when (selection) {
                    allData -> onClearAll()
                    alarmData -> onClearTraces()
                    privacyData -> onClearMetrics()
                    auditData -> onClearAudit()
                }
                confirm = null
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
                    if (reconnect) {
                        Text("系统连接已断开，请点「去管理」将知途开关关闭再重新打开即可恢复", color = BrandAmber)
                        TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                            Text("去管理")
                        }
                    }
                    PermissionRow(
                        title = "通知使用权（QQ/学习通/短信四字段感知）",
                        granted = notifEnabled,
                        onAction = {
                            context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                    )
                    HorizontalDivider()
                    PermissionRow(
                        title = "本应用的提醒通知与铃声",
                        granted = reminderEnabled,
                        onAction = {
                            val manageReminder = Intent(
                                if (notificationManager.areNotificationsEnabled()) {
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
                            onAction = {
                                val settingsIntent = Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                context.openSystemSettings(settingsIntent)
                            }
                        )
                        HorizontalDivider()
                    }
                    PermissionRow(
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
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("智能解析与隐私保护", fontWeight = FontWeight.Bold)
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
        item { NotificationWhitelistCard(whitelistConfig, onRemoved, onUpdateWhitelist) }
        item { PrivacyRecords { confirm = privacyData } }
        item {
            ReminderRecords(traces, tasks, hidden, onCheck = {
                context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
            }, onClear = { confirm = alarmData })
        }
        item {
            Disclosure("隐私边界与数据存储说明") {
                Text("事项、地点、变更历史、待核对消息和审计日志保存在本机，数据库未单独加密。已确认事项可能保留原文和取件码。")
                Text("未获准的会话不读正文。候选会话发现仅使用通知标题。截图识字在本机完成，云解析需另行授权。高德授权后地图、定位和路网查询可能发送位置与路线坐标。")
            }
        }
        item {
            Disclosure("实测诊断与解析审计") {
                Text("当前设备 · " + NotificationCaptureStore.currentDeviceLabel, fontSize = 12.sp)
                notificationMetrics.forEach { m ->
                    Text("• ${m.sourceName} · 完整正文 ${m.completeBodyCount}/${m.receivedCount} · 空壳 ${m.emptyShellCount} · 残缺 ${m.truncatedCount} · 平均 ${m.avgLatencyMs}ms · 队列满 ${m.queueFullCount}", fontSize = 12.sp)
                }
                logs.groupingBy { Triple(it.sourcePkg, it.routeLayer, it.userAction) }.eachCount().forEach { (key, count) ->
                    Text("[${key.second}] ${key.first} · ${key.third.name} · $count 条", fontSize = 12.sp)
                }
                TextButton(onClick = { confirm = auditData }) { Text("清空解析审计") }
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
            OutlinedButton(onClick = { confirm = allData }, modifier = Modifier.fillMaxWidth()) {
                Text("清空本机全部数据", color = BrandRed)
            }
        }
    }
}
