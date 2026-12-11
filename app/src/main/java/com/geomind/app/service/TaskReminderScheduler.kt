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
import com.geomind.app.data.entity.TaskEntity

/**
 * 定时防漏提醒与顺路合并行动卡调度器
 * 核心工程约束（DESIGN.md v2.1）：
 * 1. 改期确认或任务完成后，必须凭旧 alarmRequestCode 彻底撤销旧闹钟，目标旧闹钟残留率 0%；
 * 2. 兼容 Android 12+ SCHEDULE_EXACT_ALARM 权限降级，绝不因未授权精确闹钟而崩溃。
 */
object TaskReminderScheduler {

    const val CHANNEL_REMINDER = "geomind_deadline_reminder"
    const val CHANNEL_DETOUR = "geomind_detour_bundle"

    private const val EXTRA_TITLE = "extra_title"
    private const val EXTRA_DETAIL = "extra_detail"
    private const val EXTRA_TASK_ID = "extra_task_id"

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

    fun scheduleReminder(context: Context, task: TaskEntity) {
        val triggerAt = task.remindAtMillis ?: return
        if (triggerAt <= System.currentTimeMillis() || task.isCompleted) return

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, TaskReminderReceiver::class.java).apply {
            putExtra(EXTRA_TASK_ID, task.id)
            putExtra(EXTRA_TITLE, "防漏提醒：${task.title}")
            putExtra(EXTRA_DETAIL, task.detail.ifBlank { task.placeKeyword ?: "请及时确认安排" })
        }
        val pi = PendingIntent.getBroadcast(
            context,
            task.alarmRequestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    /**
     * 改期确认或任务完成时调用：凭 alarmRequestCode 彻底撤销旧闹钟
     */
    fun cancelReminder(context: Context, alarmRequestCode: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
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

    /**
     * 发送顺路合并行动卡通知（支持真实地理围栏触发与 Phase 1 位置模拟验收）
     */
    fun sendDetourBundleNotification(
        context: Context,
        placeName: String,
        tasksAtPlace: List<TaskEntity>,
        detourMinutes: Int?
    ) {
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val detourHint = detourMinutes?.let { "（顺路仅多走约 ${it} 分钟）" } ?: ""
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

class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TaskReminderScheduler.ensureChannels(context)
        val title = intent.getStringExtra("extra_title") ?: "知途防漏提醒"
        val detail = intent.getStringExtra("extra_detail") ?: "您有一项待办即将到期"
        val taskId = intent.getLongExtra("extra_task_id", 0L)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            (taskId and 0x7FFF).toInt(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(context, TaskReminderScheduler.CHANNEL_REMINDER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(detail)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        nm.notify((taskId and 0x7FFF).toInt() + 100, notification)
    }
}
