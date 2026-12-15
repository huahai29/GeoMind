package com.geomind.app.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.room.withTransaction
import com.geomind.app.AlarmAlertActivity
import com.geomind.app.MainActivity
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.AlarmGateway
import com.geomind.app.engine.AlarmMode
import com.geomind.app.engine.ExactPermissionRequired
import com.geomind.app.engine.scheduleCurrent
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.PrivacySettings
import com.geomind.app.ReminderText
import com.geomind.app.engine.RescheduleReport
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.TaskUpdateEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 定时防漏闹钟与顺路合并行动卡调度器
 * 核心工程约束（DESIGN.md v2.3）：
 * 1. 改期确认、关闭闹钟、任务完成或删除时，必须凭旧 alarmRequestCode 彻底撤销旧闹钟；
 * 2. 只改教室不改时间时，保留原 remindAtMillis 并按新 version 重挂闹钟；
 * 3. 投递前强制查 Room 核对当前 version / remindAtMillis / alarmRequestCode / isCompleted；
 * 4. 升级为真正系统级闹钟体验：setAlarmClock 穿透休眠 + 独立闹钟声道（USAGE_ALARM）持续响铃 + 锁屏全屏唤醒 AlarmAlertActivity + 5分钟小睡。
 */
object TaskReminderScheduler {
    private val reconciliation = Mutex()
    val needsExactPermission = kotlinx.coroutines.flow.MutableStateFlow(false)

    internal fun capabilities(context: Context): AlarmCapabilities {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(CHANNEL_REMINDER)
        // 权限探测出错也不能阻止普通渠道通知。
        val fullScreen = Build.VERSION.SDK_INT < 34 || runCatching { nm.canUseFullScreenIntent() }.getOrDefault(false)
        val postGranted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(
            android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return AlarmCapabilities(runCatching { canScheduleExactAlarms(context) }.getOrDefault(false), fullScreen,
            postGranted && nm.areNotificationsEnabled(), channel != null && channel.importance > NotificationManager.IMPORTANCE_NONE,
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_DEFAULT && channel.sound != null)
    }

    internal fun ordinaryAccepted(context: Context) =
        context.getSharedPreferences("reminder_mode", Context.MODE_PRIVATE).getBoolean("ordinary", false)

    fun acceptOrdinary(context: Context) {
        context.getSharedPreferences("reminder_mode", Context.MODE_PRIVATE).edit().putBoolean("ordinary", true).apply()
        needsExactPermission.value = false
    }


    // 升级渠道 ID 至 v2，确保覆盖安装后系统立即启用独立闹钟铃声与震动波形
    const val CHANNEL_REMINDER = "geomind_alarm_ringing_v2"
    const val CHANNEL_DETOUR = "geomind_detour_bundle"

    internal const val EXTRA_TASK_ID = "extra_task_id"
    internal const val EXTRA_EXPECTED_VERSION = "extra_expected_version"
    internal const val EXTRA_EXPECTED_REMIND_AT = "extra_expected_remind_at"
    internal const val EXTRA_EXPECTED_REQUEST_CODE = "extra_expected_request_code"

    internal const val ACTION_DISMISS_ALARM = "com.geomind.app.ACTION_DISMISS_ALARM"
    internal const val ACTION_SNOOZE_ALARM = "com.geomind.app.ACTION_SNOOZE_ALARM"
    internal const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    internal const val ALARM_ID = 100

    internal fun publicAlarmNotification(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("知途闹钟")
            .setContentText("有事项提醒")
            .build()

    internal fun reminderPayload(intent: Intent): ScheduledReminderPayload? {
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        val version = intent.getIntExtra(EXTRA_EXPECTED_VERSION, -1)
        val remindAt = intent.getLongExtra(EXTRA_EXPECTED_REMIND_AT, -1L)
        val requestCode = intent.getIntExtra(EXTRA_EXPECTED_REQUEST_CODE, -1)
        if (taskId <= 0 || version <= 0 || remindAt <= 0 || requestCode < 0) return null
        return ScheduledReminderPayload(taskId, version, remindAt, requestCode)
    }

    internal fun Intent.putReminderPayload(payload: ScheduledReminderPayload) {
        // PendingIntent 的匹配不比较 extras，使用 URI 隔离不同事项和版本。
        data = android.net.Uri.parse("geomind://${payload.actionIdentity}")
        putExtra(EXTRA_TASK_ID, payload.taskId)
        putExtra(EXTRA_EXPECTED_VERSION, payload.expectedVersion)
        putExtra(EXTRA_EXPECTED_REMIND_AT, payload.expectedRemindAtMillis)
        putExtra(EXTRA_EXPECTED_REQUEST_CODE, payload.expectedRequestCode)
    }

    internal suspend fun applyAlarmAction(context: Context, payload: ScheduledReminderPayload, snooze: Boolean) {
        val db = GeoMindDatabase.getInstance(context)
        val dao = db.taskDao()
        val updated = db.withTransaction {
            val task = dao.getById(payload.taskId) ?: return@withTransaction false
            if (ReminderDeliveryGuard.evaluate(payload, task) !is ReminderDeliveryDecision.Deliver) return@withTransaction false
            val now = System.currentTimeMillis()
            val version = task.version + 1
            val result = if (snooze) {
                task.copy(
                    remindAtMillis = now + 5 * 60_000L,
                    alarmRequestCode = TaskUpdateEngine.nextAlarmRequestCode(task.alarmRequestCode, task.id, version, now),
                    version = version,
                    updatedAtMillis = now
                )
            } else {
                task.copy(isCompleted = true, version = version, updatedAtMillis = now)
            }
            dao.update(result)
            db.recordReminderChange(task, result)
            true
        }
        if (updated) {
            AlarmJournal.mark(context, payload, "操作", if (snooze) "小睡" else "完成")
            reconcilePendingReminders(context)
        }
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val alarmSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val alarmAudioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val reminderChannel = NotificationChannel(
                CHANNEL_REMINDER,
                "知途 · 强力定时闹钟",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "走系统闹钟声道持续响铃与震动，锁屏全屏唤醒提醒"
                setSound(alarmSoundUri, alarmAudioAttrs)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 400, 600, 800)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setBypassDnd(true)
            }

            val detourChannel = NotificationChannel(
                CHANNEL_DETOUR,
                "知途 · 顺路合并行动卡",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "路过目标校园地点且来得及办理时触发的顺路合并提醒"
            }

            nm.createNotificationChannel(reminderChannel)
            nm.createNotificationChannel(detourChannel)
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    /**
     * 改期确认、只改教室重挂、关闭闹钟、任务完成或删除时调用：凭 alarmRequestCode 彻底撤销旧闹钟
     */
    private fun cancelReminder(context: Context, alarmRequestCode: Int, taskId: Long) {
        AlarmSoundService.silence(taskId, alarmRequestCode)
        AndroidAlarmGateway(context.applicationContext).cancel(alarmRequestCode, taskId)
        AlarmJournal.revoke(context, taskId, alarmRequestCode)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(ScheduledReminderPayload.tag(taskId, alarmRequestCode), ALARM_ID)
    }

    suspend fun reconcilePendingReminders(context: Context): Boolean = reconciliation.withLock {
        drainChanges(context.applicationContext, System.currentTimeMillis()) { _, _ -> }
    }

    private suspend fun drainChanges(
        appContext: Context, nowMillis: Long, onScheduled: (Long, AlarmMode) -> Unit
    ): Boolean {
        var synced = true
        val gateway = AndroidAlarmGateway(appContext)
        val ordinary = ordinaryAccepted(appContext)
        var waiting = false
        GeoMindDatabase.getInstance(appContext).applyPendingReminderChanges(
            cancel = { code, id -> cancelReminder(appContext, code, id) },
            schedule = { task ->
                try {
                    val mode = scheduleCurrent(task, nowMillis, gateway, ordinary)
                    if (mode != null) {
                        AlarmJournal.scheduled(appContext, task, mode.label, mode.label)
                        onScheduled(task.id, mode)
                    } else {
                        AlarmJournal.scheduled(appContext, task, "未调度，恢复时已过期", "定时提醒")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    val result = if (e is ExactPermissionRequired) {
                        waiting = true
                        "未调度，待授权精确闹钟"
                    } else "调度失败 " + e.javaClass.simpleName
                    AlarmJournal.scheduled(appContext, task, result, if (ordinary) "精确优先，允许普通" else "精确闹钟")
                    throw e // 不确认队列：授权恢复、重启或下次编辑时重新处理
                }
            },
            onFailure = { error ->
                synced = false
                if (error !is ExactPermissionRequired)
                    Log.e("GeoMindAlarm", "Reminder reconciliation will be retried", error)
            }
        )
        if (waiting || synced) needsExactPermission.value = waiting
        return synced
    }

    /** 恢复时先落库，再逐事项独立提交。单个失败不影响其他闹钟，也不会把待授权误报为已降级。 */
    suspend fun rescheduleAllActiveReminders(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): RescheduleReport = reconciliation.withLock {
        val appContext = context.applicationContext
        val db = GeoMindDatabase.getInstance(appContext)
        try {
            val activeIds = db.enqueueActiveReminders(nowMillis)
            val scheduled = mutableMapOf<Long, AlarmMode>()
            drainChanges(appContext, nowMillis) { id, mode -> scheduled[id] = mode }
            RescheduleReport(
                canScheduleExactAlarms(appContext),
                scheduled.filterValues { it == AlarmMode.EXACT }.keys.toList(),
                scheduled.filterValues { it == AlarmMode.ORDINARY }.keys.toList(),
                activeIds.filterNot(scheduled::containsKey)
            )
        } finally {
            AlarmJournal.checkMissed(appContext)
        }
    }

    internal fun buildReminderPendingIntent(
        context: Context,
        task: TaskEntity,
        flags: Int
    ): PendingIntent? {
        val remindAt = task.remindAtMillis ?: return null
        val intent = Intent(context, TaskReminderReceiver::class.java).apply {
            data = android.net.Uri.parse("geomind://scheduled/${task.id}")
            putExtra(EXTRA_TASK_ID, task.id)
            putExtra(EXTRA_EXPECTED_VERSION, task.version)
            putExtra(EXTRA_EXPECTED_REMIND_AT, remindAt)
            putExtra(EXTRA_EXPECTED_REQUEST_CODE, task.alarmRequestCode)
        }
        return PendingIntent.getBroadcast(context, task.alarmRequestCode, intent, flags)
    }

    /**
     * 发送顺路合并行动卡通知（支持真实地理围栏触发与位置模拟验收）
     */
    fun sendDetourBundleNotification(
        context: Context,
        placeName: String,
        tasksAtPlace: List<TaskEntity>,
        detourMinutes: Int?
    ) {
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val detourHint = detourMinutes?.let { "（估算顺路仅多走约 ${it} 分钟）" } ?: ""
        val content = ReminderText.detour(PrivacySettings.hidden(context), placeName, tasksAtPlace, detourHint)
        val publicText = ReminderText.detour(true, placeName, tasksAtPlace, detourHint)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context,
            9001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_DETOUR)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL_DETOUR)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(publicText.title)
                .setContentText(publicText.body).build())
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.expanded))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()

        nm.notify((placeName.hashCode() and 0x7FFF) + 1000, notification)
    }
}

private class AndroidAlarmGateway(private val context: Context) : AlarmGateway {

    private val alarmManager: AlarmManager
        get() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    override fun canScheduleExactAlarms(): Boolean =
        TaskReminderScheduler.canScheduleExactAlarms(context)

    override fun scheduleExact(task: TaskEntity) {
        val triggerAt = task.remindAtMillis ?: return
        cancelLegacy(task.alarmRequestCode)
        val pi = TaskReminderScheduler.buildReminderPendingIntent(
            context = context,
            task = task,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: error("无法创建精确闹钟请求")
        // setAlarmClock 用于精确调度，是否展示全屏通知由到点时的系统权限决定。
        val showIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val showPi = PendingIntent.getActivity(
            context,
            task.alarmRequestCode,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPi), pi)
    }

    override fun scheduleInexact(task: TaskEntity) {
        val triggerAt = task.remindAtMillis ?: return
        cancelLegacy(task.alarmRequestCode)
        val pi = TaskReminderScheduler.buildReminderPendingIntent(
            context = context,
            task = task,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: error("无法创建普通提醒请求")
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    override fun cancel(alarmRequestCode: Int, taskId: Long) {
        cancelLegacy(alarmRequestCode)
        val intent = Intent(context, TaskReminderReceiver::class.java).apply {
            data = android.net.Uri.parse("geomind://scheduled/$taskId")
        }
        cancelPending(alarmRequestCode, intent)
    }

    private fun cancelLegacy(alarmRequestCode: Int) {
        val intent = Intent(context, TaskReminderReceiver::class.java)
        cancelPending(alarmRequestCode, intent)
    }

    private fun cancelPending(alarmRequestCode: Int, intent: Intent) {
        val pi = PendingIntent.getBroadcast(
            context,
            alarmRequestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }
}

/**
 * 定时防漏闹钟广播接收器：
 * 1. 投递前强制查 Room 校验当前版本、提醒时间、请求码与完成状态；
 * 2. 校验通过后，拉起全屏闹钟页 AlarmAlertActivity + 发出持续响铃（FLAG_INSISTENT）的 CATEGORY_ALARM 闹钟通知。
 */
class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = TaskReminderScheduler.reminderPayload(intent) ?: return

        val appContext = context.applicationContext
        val received = System.currentTimeMillis()
        val lock = runCatching {
            val power = appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "GeoMind:alarmDelivery").apply { acquire(10_000L) }
        }.getOrNull()
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            var status = "权限状态未知"
            var stage = "校验"
            try {
                val delay = received - payload.expectedRemindAtMillis
                AlarmJournal.mark(appContext, payload, "广播", "延迟 " + (if (delay >= 0L) "+" else "") + delay + " ms", received)
                val currentTask = GeoMindDatabase.getInstance(appContext).taskDao().getById(payload.taskId)
                val decision = ReminderDeliveryGuard.evaluate(payload, currentTask)
                if (decision is ReminderDeliveryDecision.Drop) {
                    AlarmJournal.mark(appContext, payload, "校验", decision.guardResult(currentTask))
                    return@launch
                }
                if (decision is ReminderDeliveryDecision.Deliver) {
                    stage = "通知"
                    TaskReminderScheduler.ensureChannels(appContext)
                    val capabilities = TaskReminderScheduler.capabilities(appContext)
                    status = capabilities.status
                    if (!capabilities.canPost) {
                        AlarmJournal.mark(appContext, payload, "校验", decision.guardResult(currentTask))
                        AlarmJournal.mark(appContext, payload, "通知", "无法提交 · " + capabilities.status)
                        return@launch
                    }
                    // 事务内再次核对版本，避免查库后到闹钟投递之间恰好发生改期。
                    val db = GeoMindDatabase.getInstance(appContext)
                    db.withTransaction {
                        val latestTask = db.taskDao().getById(payload.taskId)
                        val latest = ReminderDeliveryGuard.evaluate(payload, latestTask)
                        AlarmJournal.mark(appContext, payload, "校验", latest.guardResult(latestTask))
                        if (latest !is ReminderDeliveryDecision.Deliver) return@withTransaction

                        val notificationId = TaskReminderScheduler.ALARM_ID
                        // 全屏关闭时直接由闹钟渠道播放，不请求前台服务，也不将通知设为静音。
                        val serviceRinging = capabilities.useFullScreen && capabilities.sound &&
                            AlarmSoundService.request(appContext, payload)

                        val alarmActivityIntent = Intent(appContext, AlarmAlertActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            with(TaskReminderScheduler) { putReminderPayload(payload) }
                            putExtra(AlarmAlertActivity.EXTRA_NOTIFICATION_ID, notificationId)
                            putExtra(AlarmSoundService.EXTRA_SERVICE_RINGING, serviceRinging)
                        }
                        val fullScreenPi = PendingIntent.getActivity(
                            appContext,
                            notificationId,
                            alarmActivityIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )

                        val dismissIntent = Intent(appContext, AlarmActionReceiver::class.java).apply {
                            action = TaskReminderScheduler.ACTION_DISMISS_ALARM
                            with(TaskReminderScheduler) { putReminderPayload(payload) }
                            putExtra(TaskReminderScheduler.EXTRA_NOTIFICATION_ID, notificationId)
                        }
                        val dismissPi = PendingIntent.getBroadcast(
                            appContext,
                            notificationId + 10000,
                            dismissIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )

                        val snoozeIntent = Intent(appContext, AlarmActionReceiver::class.java).apply {
                            action = TaskReminderScheduler.ACTION_SNOOZE_ALARM
                            with(TaskReminderScheduler) { putReminderPayload(payload) }
                            putExtra(TaskReminderScheduler.EXTRA_NOTIFICATION_ID, notificationId)
                        }
                        val snoozePi = PendingIntent.getBroadcast(
                            appContext,
                            notificationId + 20000,
                            snoozeIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )

                        val alarmSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                        val content = ReminderText.alarm(PrivacySettings.hidden(appContext), latest.title, latest.detail)
                        val notification = NotificationCompat.Builder(appContext, TaskReminderScheduler.CHANNEL_REMINDER)
                            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                            .setContentTitle(content.title)
                            .setContentText(content.body)
                            .setStyle(NotificationCompat.BigTextStyle().bigText(content.expanded))
                            .setCategory(NotificationCompat.CATEGORY_ALARM)
                            .setPriority(NotificationCompat.PRIORITY_MAX)
                            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                            .setPublicVersion(TaskReminderScheduler.publicAlarmNotification(appContext))
                            .setSound(alarmSoundUri)
                            .setVibrate(longArrayOf(0, 600, 400, 600, 800))
                            .setSilent(serviceRinging)
                            .setOngoing(true)
                            .setAutoCancel(false)
                            .setContentIntent(fullScreenPi)
                            .apply { if (capabilities.useFullScreen) setFullScreenIntent(fullScreenPi, true) }
                            .addAction(0, "🔕 关闭闹钟", dismissPi)
                            .addAction(0, "⏱ 5分钟后再响", snoozePi)
                            .build()

                        // FLAG_INSISTENT：让闹钟铃声与震动持续循环，直到用户点关闭或点进全屏响铃页
                        if (!serviceRinging && capabilities.sound) notification.flags = notification.flags or Notification.FLAG_INSISTENT

                        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(payload.notificationTag, notificationId, notification)
                        AlarmJournal.mark(appContext, payload, "通知", "已提交系统 · " + capabilities.status)
                        Log.i("GeoMindAlarm", "Reminder posted, foreground sound requested=$serviceRinging")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                if (stage == "通知") AlarmSoundService.silence(payload.taskId, payload.expectedRequestCode)
                AlarmJournal.mark(appContext, payload, stage, "失败 " + e.javaClass.simpleName + " · " + status)
                Log.e("GeoMindAlarm", "Reminder operation failed in " + javaClass.simpleName, e)
            } finally {
                runCatching { if (lock?.isHeld == true) lock.release() }
                try { AlarmJournal.flush() } finally { pendingResult.finish() }
            }
        }
    }
}

/**
 * 通知栏悬浮横幅快捷操作接收器（一键关闭闹钟 / 5分钟后再响）
 */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = TaskReminderScheduler.reminderPayload(intent) ?: return
        AlarmSoundService.silence(payload.taskId, payload.expectedRequestCode)
        val notificationId = intent.getIntExtra(TaskReminderScheduler.EXTRA_NOTIFICATION_ID, -1)
        val appContext = context.applicationContext
        if (notificationId > 0) {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(payload.notificationTag, notificationId)
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    TaskReminderScheduler.ACTION_DISMISS_ALARM -> AlarmJournal.mark(appContext, payload, "操作", "关闭")
                    TaskReminderScheduler.ACTION_SNOOZE_ALARM ->
                        TaskReminderScheduler.applyAlarmAction(appContext, payload, snooze = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                AlarmJournal.mark(appContext, payload, "操作", "失败 " + e.javaClass.simpleName)
                Log.e("GeoMindAlarm", "Reminder operation failed in " + javaClass.simpleName, e)
            } finally {
                try { AlarmJournal.flush() } finally { pendingResult.finish() }
            }
        }
    }
}

/**
 * 开机、时间/时区变化、应用更新与精确闹钟权限恢复广播接收器
 * 共用 TaskReminderScheduler.rescheduleAllActiveReminders 重排逻辑。
 */
class ReminderRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val supported = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
        if (action !in supported) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TaskReminderScheduler.rescheduleAllActiveReminders(appContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.e("GeoMindAlarm", "Reminder operation failed in " + javaClass.simpleName, e)
            } finally {
                try { AlarmJournal.flush() } finally { pendingResult.finish() }
            }
        }
    }
}
