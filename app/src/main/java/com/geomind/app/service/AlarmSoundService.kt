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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Sound is owned by the service so it can play with the display off. */
internal class AlarmSoundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ringing = linkedMapOf<ScheduledReminderPayload, Job>()
    private var player: MediaPlayer? = null
    private var prepared: CompletableDeferred<Boolean>? = null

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
        val ack = pending[payload]
        try {
            startForeground(STATUS_ID, status(payload))
        } catch (failure: RuntimeException) {
            ack?.finish(AlarmPlayback.SYSTEM)
            AlarmJournal.mark(this, payload, "响铃", "前台服务失败 " + failure.javaClass.simpleName)
            if (ringing.isEmpty()) stopSelf(startId)
            return START_NOT_STICKY
        }
        // 广播已经超时并交给系统响铃时，迟到的服务不能再启动播放器。
        if (ack == null || ack.finished) {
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
                                if (pending[payload] !== ack || ack.finished) return@first true
                                val started = startSound().await()
                                val outcome = if (started) AlarmPlayback.PLAYING else AlarmPlayback.SYSTEM
                                if (!ack.finish(outcome) || !started) return@first true
                            }
                            !valid
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e("GeoMindAlarm", "Foreground alarm playback failed", error)
                } finally {
                    ack.finish(AlarmPlayback.SYSTEM)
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

    private fun startSound(): CompletableDeferred<Boolean> {
        prepared?.let { return it }
        val ready = CompletableDeferred<Boolean>()
        prepared = ready
        val manager = getSystemService(NotificationManager::class.java)
        val sound = manager.getNotificationChannel(TaskReminderScheduler.CHANNEL_REMINDER)?.sound ?: run {
            releasePlayer()
            return ready
        }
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
                        ready.complete(it.isPlaying)
                    } catch (error: RuntimeException) {
                        Log.e("GeoMindAlarm", "Could not start prepared alarm sound", error)
                        releasePlayer()
                    }
                }
            }
            media.setOnErrorListener { failed, what, extra ->
                if (player !== failed) return@setOnErrorListener true
                Log.w("GeoMindAlarm", "Alarm sound failed: $what/$extra")
                releasePlayer()
                true
            }
            media.prepareAsync()
        } catch (error: Exception) {
            releasePlayer()
            throw error
        }
        return ready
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
        prepared?.complete(false)
        prepared = null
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
        private val pending = mutableMapOf<ScheduledReminderPayload, AlarmPlaybackAttempt>()
        private var current: AlarmSoundService? = null

        // 与 Service 回调同在主线程管理交接，等待期间不得持有 Room 事务。
        suspend fun request(context: Context, payload: ScheduledReminderPayload): AlarmPlayback = withContext(Dispatchers.Main) {
            pending[payload]?.let { return@withContext it.await() }
            if (current?.ringing?.containsKey(payload) == true && current?.player?.isPlaying == true) {
                return@withContext AlarmPlayback.PLAYING
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = manager.getNotificationChannel(TaskReminderScheduler.CHANNEL_REMINDER)
            if (!manager.areNotificationsEnabled() || channel == null ||
                channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null
            ) return@withContext AlarmPlayback.SYSTEM
            val intent = Intent(context, AlarmSoundService::class.java).apply {
                with(TaskReminderScheduler) { putReminderPayload(payload) }
            }
            val ack = AlarmPlaybackAttempt()
            var outcome = AlarmPlayback.SYSTEM
            pending[payload] = ack
            try {
                context.startForegroundService(intent)
                outcome = ack.await()
                outcome
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) {
                Log.w("GeoMindAlarm", "Foreground playback unavailable: ${error.javaClass.simpleName}")
                AlarmPlayback.SYSTEM
            } finally {
                pending.remove(payload)
                if (outcome != AlarmPlayback.PLAYING) {
                    ack.finish(AlarmPlayback.SYSTEM)
                    current?.let { service ->
                        service.ringing.remove(payload)?.let {
                            it.cancel()
                            service.updateStatus()
                        }
                    }
                }
            }
        }

        fun silence(taskId: Long, requestCode: Int) {
            main.post {
                pending.forEach { (payload, ack) ->
                    if (payload.taskId == taskId && payload.expectedRequestCode == requestCode) ack.finish(AlarmPlayback.DISMISSED)
                }
                val service = current ?: return@post
                val matches = service.ringing.keys.filter { it.taskId == taskId && it.expectedRequestCode == requestCode }
                matches.forEach { service.ringing.remove(it)?.cancel() }
                if (matches.isNotEmpty()) service.updateStatus()
            }
        }
    }
}
