package com.geomind.app.service

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.geomind.app.MainActivity
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.AlarmGateway
import com.geomind.app.engine.AlarmRescheduleCoordinator
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.RescheduleReport
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 定时防漏提醒与顺路合并行动卡调度器
 * 核心工程约束（DESIGN.md v2.2）：
 * 1. 改期确认、任务完成或删除时，必须凭旧 alarmRequestCode 彻底撤销旧闹钟；
 * 2. 只改教室不改时间时，保留原 remindAtMillis 并按新 version 重挂闹钟，避免旧广播因版本不一致被丢弃；
 * 3. 投递前强制查 Room 核对当前 version / remindAtMillis / alarmRequestCode / isCompleted，通知内容直接读 Room 最新字段；
 * 4. 开机与精确闹钟权限恢复共用同一套重排逻辑，注册前检查权限，未授权时安全降级不崩溃。
 */
object TaskReminderScheduler {

    const val CHANNEL_REMINDER = "geomind_deadline_reminder"
    const val CHANNEL_DETOUR = "geomind_detour_bundle"

    internal const val EXTRA_TASK_ID = "extra_task_id"
    internal const val EXTRA_EXPECTED_VERSION = "extra_expected_version"
    internal const val EXTRA_EXPECTED_REMIND_AT = "extra_expected_remind_at"
    internal const val EXTRA_EXPECTED_REQUEST_CODE = "extra_expected_request_code"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val reminderChannel = NotificationChannel(
                CHANNEL_REMINDER,
                "知途 · 截止时间防漏提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "作业 DDL、调课与会员自动续费防漏定时提醒"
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

    fun scheduleReminder(context: Context, task: TaskEntity) {
        val triggerAt = task.remindAtMillis ?: return
        if (triggerAt <= System.currentTimeMillis() || task.isCompleted) return

        val gateway = AndroidAlarmGateway(context.applicationContext)
        if (gateway.canScheduleExactAlarms()) {
            gateway.scheduleExact(task)
        } else {
            gateway.scheduleInexact(task)
        }
    }

    /**
     * 改期确认、只改教室重挂、任务完成或删除时调用：凭 alarmRequestCode 彻底撤销旧闹钟
     */
    fun cancelReminder(context: Context, alarmRequestCode: Int) {
        AndroidAlarmGateway(context.applicationContext).cancel(alarmRequestCode)
    }

    /**
     * 开机恢复与精确闹钟权限恢复共用重排入口
     */
    suspend fun rescheduleAllActiveReminders(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): RescheduleReport {
        val appContext = context.applicationContext
        val activeTasks = GeoMindDatabase.getInstance(appContext).taskDao().getActiveTasks()
        return AlarmRescheduleCoordinator.rescheduleAllActiveReminders(
            tasks = activeTasks,
            nowMillis = nowMillis,
            gateway = AndroidAlarmGateway(appContext)
        )
    }

    internal fun buildReminderPendingIntent(
        context: Context,
        task: TaskEntity,
        flags: Int
    ): PendingIntent? {
        val remindAt = task.remindAtMillis ?: return null
        val intent = Intent(context, TaskReminderReceiver::class.java).apply {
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
        val contentLines = tasksAtPlace.joinToString("\n") { t ->
            val extra = t.detail.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
            "• ${t.title}$extra"
        }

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
            .setContentTitle("顺路提醒：$placeName 有 ${tasksAtPlace.size} 件事可顺手办$detourHint")
            .setContentText(tasksAtPlace.firstOrNull()?.let { "${it.title} ${it.detail}" } ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentLines))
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
        val pi = TaskReminderScheduler.buildReminderPendingIntent(
            context = context,
            task = task,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    override fun scheduleInexact(task: TaskEntity) {
        val triggerAt = task.remindAtMillis ?: return
        val pi = TaskReminderScheduler.buildReminderPendingIntent(
            context = context,
            task = task,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    override fun cancel(alarmRequestCode: Int) {
        val intent = Intent(context, TaskReminderReceiver::class.java)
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
 * 定时防漏提醒广播接收器：
 * 投递前强制查 Room 校验当前版本、提醒时间、请求码与完成状态，并直接从 Room 读取最新标题与教室。
 */
class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getLongExtra(TaskReminderScheduler.EXTRA_TASK_ID, -1L)
        val expectedVersion = intent.getIntExtra(TaskReminderScheduler.EXTRA_EXPECTED_VERSION, -1)
        val expectedRemindAt = intent.getLongExtra(TaskReminderScheduler.EXTRA_EXPECTED_REMIND_AT, -1L)
        val expectedRequestCode = intent.getIntExtra(TaskReminderScheduler.EXTRA_EXPECTED_REQUEST_CODE, -1)
        if (taskId <= 0L || expectedVersion <= 0 || expectedRemindAt <= 0L) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentTask = GeoMindDatabase.getInstance(appContext).taskDao().getById(taskId)
                val decision = ReminderDeliveryGuard.evaluate(
                    payload = ScheduledReminderPayload(
                        taskId = taskId,
                        expectedVersion = expectedVersion,
                        expectedRemindAtMillis = expectedRemindAt,
                        expectedRequestCode = expectedRequestCode
                    ),
                    currentTask = currentTask
                )
                if (decision is ReminderDeliveryDecision.Deliver) {
                    TaskReminderScheduler.ensureChannels(appContext)
                    val openIntent = Intent(appContext, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    val pi = PendingIntent.getActivity(
                        appContext,
                        (decision.taskId and 0x7FFF).toInt(),
                        openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    val notification = NotificationCompat.Builder(appContext, TaskReminderScheduler.CHANNEL_REMINDER)
                        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                        .setContentTitle(decision.title)
                        .setContentText(decision.detail)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(decision.detail))
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setAutoCancel(true)
                        .setContentIntent(pi)
                        .build()

                    nm.notify((decision.taskId and 0x7FFF).toInt() + 100, notification)
                }
            } finally {
                pendingResult.finish()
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
            } finally {
                pendingResult.finish()
            }
        }
    }
}
