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
import com.geomind.app.data.entity.ReminderResolution
import com.geomind.app.engine.REMINDER_GRACE_MS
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
 * 4. setAlarmClock 精确调度；通知渠道管理铃声和震动，全屏页只提供操作。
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
    internal const val ALARM_ID = 100

    internal fun publicAlarmNotification(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("知途闹钟")
            .setContentText("有事项提醒")
            .build()

    /** 只允许系统渠道出声；全屏只是展示，不切换播放方式，也不绕过静音渠道。 */
    internal fun buildAlarmNotification(
        context: Context,
        payload: ScheduledReminderPayload,
        reminder: ReminderDeliveryDecision.Deliver,
        capabilities: AlarmCapabilities
    ): Notification? {
        if (!capabilities.canPost) return null

        val open = Intent(context, AlarmAlertActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putReminderPayload(payload)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(context, ALARM_ID, open, flags)
        fun actionPendingIntent(actionName: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, AlarmActionReceiver::class.java).apply {
                action = actionName
                putReminderPayload(payload)
            }
            return PendingIntent.getBroadcast(context, requestCode, intent, flags)
        }
        val dismiss = actionPendingIntent(ACTION_DISMISS_ALARM, ALARM_ID + 10000)
        val snooze = actionPendingIntent(ACTION_SNOOZE_ALARM, ALARM_ID + 20000)
        val content = ReminderText.alarm(PrivacySettings.hidden(context), reminder.title, reminder.detail)
        return NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.expanded))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicAlarmNotification(context))
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openPi)
            .setDeleteIntent(dismiss)
            .apply { if (capabilities.useFullScreen) setFullScreenIntent(openPi, true) }
            .addAction(0, "🔕 关闭闹钟", dismiss)
            .addAction(0, "⏱ 5分钟后再响", snooze)
            .build()
            .apply {
                // Android 决定是否及何时循环：通知撤回或打开通知栏都可能停止铃声。
                if (capabilities.sound) this.flags = this.flags or Notification.FLAG_INSISTENT
            }
    }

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
                TaskUpdateEngine.snooze(task, now)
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
                description = "按系统通知渠道设置播放铃声和震动，全屏提醒由系统按授权显示"
                setSound(alarmSoundUri, alarmAudioAttrs)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 400, 600, 800)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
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
        AndroidAlarmGateway(context.applicationContext).cancel(alarmRequestCode, taskId)
        AlarmJournal.revoke(context, taskId, alarmRequestCode)
        cancelAlarmPresentation(context, taskId, alarmRequestCode)
    }

    // 铃声属于该条系统通知：所有停止入口取消同一 taskId/requestCode 标识。
    internal fun cancelAlarmPresentation(context: Context, taskId: Long, requestCode: Int) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(ScheduledReminderPayload.tag(taskId, requestCode), ALARM_ID)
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
        var nextRetry = Long.MAX_VALUE
        GeoMindDatabase.getInstance(appContext).drainReminderQueue(
            nowMillis = nowMillis,
            cancel = { code, id -> cancelReminder(appContext, code, id) },
            schedule = { task ->
                try {
                    val mode = checkNotNull(scheduleCurrent(task, nowMillis, gateway, ordinary, recoverDue = true))
                    AlarmJournal.scheduled(appContext, task, mode.label, mode.label)
                    onScheduled(task.id, mode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    val result = if (e is ExactPermissionRequired) {
                        waiting = true
                        // 只能等授权或到期收口，不得借重试绕过用户对普通模式的选择。
                        nextRetry = minOf(nextRetry, requireNotNull(task.remindAtMillis) + REMINDER_GRACE_MS + 1)
                        "未调度，待授权精确闹钟"
                    } else "调度失败 " + e.javaClass.simpleName
                    AlarmJournal.scheduled(appContext, task, result, if (ordinary) "精确优先，允许普通" else "精确闹钟")
                    throw e // 不确认队列：授权恢复、重启或下次编辑时重新处理
                }
            },
            missed = { task -> AlarmJournal.scheduled(appContext, task, "未调度，已错过补偿窗口", "定时提醒") },
            onFailure = { error ->
                synced = false
                if (error !is ExactPermissionRequired) {
                    nextRetry = minOf(nextRetry, nowMillis + 60_000L)
                    Log.e("GeoMindAlarm", "Reminder reconciliation will be retried", error)
                }
            }
        )
        updateQueueRetry(appContext, nextRetry.takeUnless { it == Long.MAX_VALUE })
        if (waiting || synced) needsExactPermission.value = waiting
        return synced
    }

    /** 一份待同步队列共用一条延迟唤醒。只重试持久队列，不直接投递任何提醒。 */
    private fun updateQueueRetry(context: Context, at: Long?) {
        try {
            val flags = if (at == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT
            val retry = PendingIntent.getBroadcast(context, 0, Intent(context, ReminderRetryReceiver::class.java),
                flags or PendingIntent.FLAG_IMMUTABLE) ?: return
            val alarms = context.getSystemService(AlarmManager::class.java)
            if (at == null) {
                alarms.cancel(retry)
                retry.cancel()
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, retry)
            }
        } catch (e: RuntimeException) {
            // Room 仍保留待同步行；前台、开机及权限恢复会再次尝试。
            Log.w("GeoMindAlarm", "Queue retry unavailable: " + e.javaClass.simpleName)
        }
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
        // 延迟补偿使用新的系统触发点，但载荷始终保留数据库中的原计划时刻。
        val triggerAt = maxOf(task.remindAtMillis ?: return, System.currentTimeMillis() + 1L)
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
        // 延迟补偿使用新的系统触发点，但载荷始终保留数据库中的原计划时刻。
        val triggerAt = maxOf(task.remindAtMillis ?: return, System.currentTimeMillis() + 1L)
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
 * 2. 校验通过后提交 CATEGORY_ALARM 通知；铃声、震动和全屏展示均受系统设置约束。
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
                val decision = ReminderDeliveryGuard.checkAtBroadcast(payload, currentTask, received)
                if (decision is ReminderDeliveryDecision.Drop) {
                    AlarmJournal.mark(appContext, payload, "校验", decision.guardResult(currentTask))
                    if (decision.reason == com.geomind.app.engine.ReminderDropReason.TOO_EARLY) {
                        // 提前广播可能已消耗系统的一次性闹钟。只为仍有效的实例重新排队。
                        val db = GeoMindDatabase.getInstance(appContext)
                        db.withTransaction {
                            val latest = db.taskDao().getById(payload.taskId)
                            if (ReminderDeliveryGuard.evaluateForDelivery(payload, latest) is ReminderDeliveryDecision.Deliver)
                                db.recordReminderChange(null, latest)
                        }
                        TaskReminderScheduler.reconcilePendingReminders(appContext)
                    }
                    return@launch
                }
                if (decision is ReminderDeliveryDecision.Deliver) {
                    stage = "通知"
                    TaskReminderScheduler.ensureChannels(appContext)
                    val capabilities = TaskReminderScheduler.capabilities(appContext)
                    status = capabilities.status
                    if (!capabilities.canPost) {
                        AlarmJournal.mark(appContext, payload, "校验", decision.guardResult(currentTask))
                        GeoMindDatabase.getInstance(appContext).resolveReminder(payload, ReminderResolution.MISSED)
                        AlarmJournal.mark(appContext, payload, "通知", "无法提交 · " + capabilities.status)
                        return@launch
                    }
                    // 事务内再次核对版本，避免查库后到闹钟投递之间恰好发生改期。
                    val db = GeoMindDatabase.getInstance(appContext)
                    db.withTransaction {
                        val latestTask = db.taskDao().getById(payload.taskId)
                        val latest = ReminderDeliveryGuard.evaluateForDelivery(payload, latestTask)
                        AlarmJournal.mark(appContext, payload, "校验", latest.guardResult(latestTask))
                        if (latest !is ReminderDeliveryDecision.Deliver) return@withTransaction

                        val notification = TaskReminderScheduler.buildAlarmNotification(
                            appContext, payload, latest, capabilities
                        ) ?: return@withTransaction
                        if (!db.resolveReminder(payload, ReminderResolution.SUBMITTED)) return@withTransaction
                        val nm = appContext.getSystemService(NotificationManager::class.java)
                        nm.notify(payload.notificationTag, TaskReminderScheduler.ALARM_ID, notification)
                        AlarmJournal.mark(appContext, payload, "通知", "已提交系统 · " + capabilities.status)
                        Log.i("GeoMindAlarm", "Reminder notification submitted to Android")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                if (stage == "通知") {
                    runCatching { GeoMindDatabase.getInstance(appContext).resolveReminder(payload, ReminderResolution.MISSED) }
                }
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
        val action = intent.action?.takeIf {
            it == TaskReminderScheduler.ACTION_DISMISS_ALARM || it == TaskReminderScheduler.ACTION_SNOOZE_ALARM
        } ?: return
        val appContext = context.applicationContext
        TaskReminderScheduler.cancelAlarmPresentation(appContext, payload.taskId, payload.expectedRequestCode)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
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

/** 私有系统闹钟仅充当重试信号，不接收任务参数或通知正文。 */
class ReminderRetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TaskReminderScheduler.reconcilePendingReminders(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w("GeoMindAlarm", "Unable to drain reminder queue: " + e.javaClass.simpleName)
            } finally {
                pending.finish()
            }
        }
    }
}
