package com.geomind.app

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.service.AlarmCapabilities
import com.geomind.app.service.TaskReminderScheduler
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmNotificationPresentationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val payload = ScheduledReminderPayload(91L, 1, 2_000L, 9)
    private val reminder = ReminderDeliveryDecision.Deliver(91L, "合成提醒", "合成内容", null, 1)
    private val enabled = AlarmCapabilities(exact = true, fullScreen = true,
        notifications = true, channel = true, sound = true)

    @Test
    fun fullscreenPermissionChangesOnlyTheVisualIntentNotTheChannelPlayback() {
        val fullScreen = requireNotNull(TaskReminderScheduler.buildAlarmNotification(context, payload, reminder, enabled))
        val notificationOnly = requireNotNull(TaskReminderScheduler.buildAlarmNotification(
            context, payload, reminder, enabled.copy(fullScreen = false)
        ))

        assertNotNull(fullScreen.fullScreenIntent)
        assertNull(notificationOnly.fullScreenIntent)
        for (notification in listOf(fullScreen, notificationOnly)) {
            assertEquals(Notification.CATEGORY_ALARM, notification.category)
            assertEquals(TaskReminderScheduler.CHANNEL_REMINDER, notification.channelId)
            assertEquals(Notification.GROUP_ALERT_ALL, notification.groupAlertBehavior)
            assertNotEquals(0, notification.flags and Notification.FLAG_INSISTENT)
            assertEquals(notification.actions.first().actionIntent, notification.deleteIntent)
            assertNotEquals(notification.actions.first().actionIntent, notification.actions.last().actionIntent)
        }
    }

    @Test
    fun respectsBlockedAlertsAndDoesNotRequestRepeatForSilentChannel() {
        for (blocked in listOf(enabled.copy(channel = false), enabled.copy(notifications = false))) {
            assertNull(TaskReminderScheduler.buildAlarmNotification(context, payload, reminder, blocked))
        }
        val silent = requireNotNull(TaskReminderScheduler.buildAlarmNotification(
            context, payload, reminder, enabled.copy(sound = false)
        ))
        assertEquals(0, silent.flags and Notification.FLAG_INSISTENT)
        assertEquals(TaskReminderScheduler.CHANNEL_REMINDER, silent.channelId)
    }

    @Test
    fun alarmsSharingRequestCodeStillHaveSeparateDismissActions() {
        val other = payload.copy(taskId = 92)
        val first = requireNotNull(TaskReminderScheduler.buildAlarmNotification(context, payload, reminder, enabled))
        val second = requireNotNull(TaskReminderScheduler.buildAlarmNotification(
            context, other, reminder.copy(taskId = other.taskId), enabled
        ))
        assertNotEquals(payload.notificationTag, other.notificationTag)
        assertNotEquals(first.deleteIntent, second.deleteIntent)
    }
}
