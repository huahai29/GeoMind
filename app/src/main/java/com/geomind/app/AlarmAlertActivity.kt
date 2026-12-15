package com.geomind.app

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.widget.Toast
import android.view.WindowManager
import com.geomind.app.service.AlarmSoundService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.GeoMindTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 系统级全屏闹钟响铃页面：
 * - 支持锁屏自动亮屏弹出（showWhenLocked + turnScreenOn）；
 * - 走独立闹钟声道（USAGE_ALARM）循环播放系统闹钟铃声 + 周期性震动；
 * - 提供【关闭闹钟】/【5 分钟后再响】/【标记已解决】三大盲操按钮。
 */
class AlarmAlertActivity : ComponentActivity() {

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var alarmPayload: ScheduledReminderPayload? = null
    private var notificationId: Int = -1
    private var validation: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenDisplay()

        showReminder(intent)
        setContent {
            GeoMindTheme {
                AlarmAlertScreen(
                    onDismissAlarm = {
                        alarmPayload?.let { payload ->
                            AlarmSoundService.silence(payload.taskId, payload.expectedRequestCode)
                            com.geomind.app.service.AlarmJournal.mark(this, payload, "操作", "关闭")
                        }
                        stopAlarmRingAndVibrate()
                        finish()
                    },
                    onSnoozeFiveMinutes = { applyReminderAction(snooze = true) },
                    onMarkResolved = { applyReminderAction(snooze = false) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showReminder(intent)
    }

    private fun showReminder(intent: Intent) {
        val payload = TaskReminderScheduler.reminderPayload(intent) ?: run {
            finish()
            return
        }
        validation?.cancel()
        stopAlarmRingAndVibrate(cancelNotification = false)
        alarmPayload = payload
        notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        validation = lifecycleScope.launch {
            try {
                var started = false
                (application as GeoMindApplication).database.taskDao().observeById(payload.taskId).collect { task ->
                    if (isFinishing || isDestroyed || alarmPayload != payload) return@collect
                    if (ReminderDeliveryGuard.evaluate(payload, task) !is ReminderDeliveryDecision.Deliver) {
                        stopAlarmRingAndVibrate()
                        finish()
                    } else if (!started && !intent.getBooleanExtra(AlarmSoundService.EXTRA_SERVICE_RINGING, false) &&
                        TaskReminderScheduler.capabilities(this@AlarmAlertActivity).let { it.canPost && it.sound }) {
                        started = true
                        startAlarmRingAndVibrate()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (alarmPayload == payload) finish()
            }
        }
    }

    override fun onDestroy() {
        stopAlarmRingAndVibrate(cancelNotification = false)
        super.onDestroy()
    }

    private fun configureLockScreenDisplay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun startAlarmRingAndVibrate() {
        runCatching {
            val alarmUri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_NOTIFICATION)
                ?: return
            val player = MediaPlayer()
            mediaPlayer = player
            player.setDataSource(this, alarmUri)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            player.isLooping = true
            player.prepare()
            player.start()
        }.onFailure {
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            return
        }

        // 只有全屏页开始响铃后，才停掉通知渠道的备用铃声。
        cancelAlarmNotification()

        // 2. 闹钟节奏持续震动
        runCatching {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 600, 400, 600, 800)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
        }
    }

    private fun stopAlarmRingAndVibrate(cancelNotification: Boolean = true) {
        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
            mediaPlayer = null
        }
        runCatching {
            vibrator?.cancel()
            vibrator = null
        }
        if (cancelNotification) cancelAlarmNotification()
    }

    private fun cancelAlarmNotification() {
        if (notificationId > 0) {
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                alarmPayload?.let { nm.cancel(it.notificationTag, notificationId) }
            }
        }
    }

    private fun applyReminderAction(snooze: Boolean) {
        val payload = alarmPayload ?: return
        AlarmSoundService.silence(payload.taskId, payload.expectedRequestCode)
        validation?.cancel()
        stopAlarmRingAndVibrate()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    TaskReminderScheduler.applyAlarmAction(applicationContext, payload, snooze)
                }
                if (alarmPayload == payload) finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.e("GeoMindAlarm", "Could not update the alarm task", e)
                Toast.makeText(this@AlarmAlertActivity, "修改闹钟失败，请重试。", Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        const val EXTRA_NOTIFICATION_ID = "alarm_extra_notification_id"
    }
}

@Composable
private fun AlarmAlertScreen(
    onDismissAlarm: () -> Unit,
    onSnoozeFiveMinutes: () -> Unit,
    onMarkResolved: () -> Unit
) {
    val nowTimeText = remember { SimpleDateFormat("HH:mm", Locale.CHINA).format(Date()) }
    val nowDateText = remember { SimpleDateFormat("MM月dd日 E", Locale.CHINA).format(Date()) }

    val pulse = rememberInfiniteTransition(label = "alarm_pulse")
    val iconScale by pulse.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0B132B), Color(0xFF1E3A8A), Color(0xFF0F172A))
                )
            )
            .padding(horizontal = 24.dp, vertical = 48.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 顶部脉冲闹钟与实时大时钟
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .scale(iconScale)
                        .clip(CircleShape)
                        .background(Color(0x3360A5FA)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Alarm,
                        contentDescription = null,
                        tint = Color(0xFF93C5FD),
                        modifier = Modifier.size(48.dp)
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = nowTimeText,
                    fontSize = 62.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    letterSpacing = 2.sp
                )
                Text(
                    text = "知途闹钟提醒 · $nowDateText",
                    fontSize = 14.sp,
                    color = Color(0xFFBFDBFE)
                )
            }

            // 中部事项详情卡片
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0x22FFFFFF)),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "有事项提醒",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "解锁后可在事项清单查看详情",
                        fontSize = 14.sp,
                        color = Color(0xFFE2E8F0),
                        textAlign = TextAlign.Center
                    )
                }
            }

            // 底部 3 个大操作按钮
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onDismissAlarm,
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                ) {
                    Text("🔕 关闭闹钟（我知道了）", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onSnoozeFiveMinutes,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("⏱ 5 分钟后再响", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onMarkResolved,
                        colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("✅ 标记已解决", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
