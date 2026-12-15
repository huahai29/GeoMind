package com.geomind.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Sound is owned by the service so it can play with the display off. */
internal class AlarmSoundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ringing = linkedMapOf<ScheduledReminderPayload, Job>()
    private var player: MediaPlayer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "知途闹钟播放状态", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val payload = intent?.let(TaskReminderScheduler::reminderPayload)
        if (payload == null) {
            if (ringing.isEmpty()) stopSelf()
            return START_NOT_STICKY
        }
        startForeground(STATUS_ID, status(payload))
        if (mutedUntil[payload.taskId to payload.expectedRequestCode]?.let { it > SystemClock.elapsedRealtime() } == true) {
            updateStatus()
            return START_NOT_STICKY
        }
        if (payload !in ringing) {
            ringing[payload] = scope.launch {
                try {
                    withTimeoutOrNull(120_000L) {
                        val task = GeoMindDatabase.getInstance(this@AlarmSoundService).taskDao().observeById(payload.taskId)
                        var accepted = false
                        task.first {
                            val valid = ReminderDeliveryGuard.evaluate(payload, it) is ReminderDeliveryDecision.Deliver
                            if (valid && !accepted) {
                                accepted = true
                                startSound()
                            }
                            !valid
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e("GeoMindAlarm", "Foreground alarm playback failed", error)
                } finally {
                    if (ringing.remove(payload) != null) updateStatus()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun status(payload: ScheduledReminderPayload): android.app.Notification {
        val dismiss = Intent(this, AlarmActionReceiver::class.java).apply {
            action = TaskReminderScheduler.ACTION_DISMISS_ALARM
            with(TaskReminderScheduler) { putReminderPayload(payload) }
            putExtra(TaskReminderScheduler.EXTRA_NOTIFICATION_ID, TaskReminderScheduler.ALARM_ID)
        }
        val stop = PendingIntent.getBroadcast(this, STATUS_ID, dismiss,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("知途闹钟")
            .setContentText("有事项提醒")
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "停止响铃", stop)
            .build()
    }

    private fun startSound() {
        if (player != null) return
        val manager = getSystemService(NotificationManager::class.java)
        val sound = manager.getNotificationChannel(TaskReminderScheduler.CHANNEL_REMINDER)?.sound ?: return
        val media = MediaPlayer()
        player = media
        try {
            media.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            media.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            media.setDataSource(this, sound)
            media.isLooping = true
            media.setOnPreparedListener {
                if (player === it) {
                    try {
                        it.start()
                    } catch (error: IllegalStateException) {
                        Log.e("GeoMindAlarm", "Could not start prepared alarm sound", error)
                        releasePlayer()
                    }
                }
            }
            media.setOnErrorListener { _, what, extra ->
                Log.w("GeoMindAlarm", "Alarm sound failed: $what/$extra")
                releasePlayer()
                true
            }
            media.prepareAsync()
        } catch (error: Exception) {
            releasePlayer()
            throw error
        }
    }

    private fun updateStatus() {
        val remaining = ringing.keys.lastOrNull()
        if (remaining == null) {
            releasePlayer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            startForeground(STATUS_ID, status(remaining))
        }
    }

    private fun releasePlayer() {
        val media = player
        player = null
        media?.release()
    }

    override fun onDestroy() {
        if (current === this) current = null
        ringing.clear()
        scope.cancel()
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVICE_RINGING = "extra_service_ringing"
        private const val STATUS_CHANNEL = "geomind_alarm_playback_status"
        private const val STATUS_ID = 101
        private val main = Handler(Looper.getMainLooper())
        private val mutedUntil = linkedMapOf<Pair<Long, Int>, Long>()
        private var current: AlarmSoundService? = null

        fun request(context: Context, payload: ScheduledReminderPayload): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = manager.getNotificationChannel(TaskReminderScheduler.CHANNEL_REMINDER)
            if (!manager.areNotificationsEnabled() || channel == null ||
                channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null
            ) return false
            val intent = Intent(context, AlarmSoundService::class.java).apply {
                with(TaskReminderScheduler) { putReminderPayload(payload) }
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (error: RuntimeException) {
                Log.w("GeoMindAlarm", "Foreground playback unavailable: ${error.javaClass.simpleName}")
                false
            }
        }

        fun silence(taskId: Long, requestCode: Int) {
            main.post {
                val now = SystemClock.elapsedRealtime()
                mutedUntil.entries.removeAll { it.value <= now }
                mutedUntil[taskId to requestCode] = now + 120_000L
                if (mutedUntil.size > 64) mutedUntil.remove(mutedUntil.keys.first())
                val service = current ?: return@post
                val matches = service.ringing.keys.filter { it.taskId == taskId && it.expectedRequestCode == requestCode }
                matches.forEach { service.ringing.remove(it)?.cancel() }
                if (matches.isNotEmpty()) service.updateStatus()
            }
        }
    }
}
