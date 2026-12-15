package com.geomind.app

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.AlarmMode
import com.geomind.app.engine.ExactPermissionRequired
import com.geomind.app.service.recordMissedBroadcasts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AlarmRecoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 关闭 Room 再重新打开，不依赖全局数据库或真实手机的闹钟权限。 */
    private suspend fun reopen(block: suspend (GeoMindDatabase) -> Unit, after: suspend (GeoMindDatabase) -> Unit) {
        val file = "alarm-recovery-" + UUID.randomUUID() + ".db"
        try {
            for (step in listOf(block, after)) {
                val db = Room.databaseBuilder(context, GeoMindDatabase::class.java, file).build()
                try { step(db) } finally { db.close() }
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test fun permissionFailureKeepsOnlyLatestRetryAndCancelSurvivesRestart() = runBlocking {
        val requests = mutableListOf<Int>()
        val cancelled = mutableSetOf<Int>()
        reopen({ db ->
            for (code in listOf(11, 21, 31)) {
                val task = TaskEntity(title = "测试", alarmRequestCode = code, remindAtMillis = 200)
                val current = task.copy(id = db.insertTaskWithReminder(task))
                if (code == 31) continue
                val updated = current.copy(version = 2, alarmRequestCode = code + 1, isCompleted = code == 21,
                    remindAtMillis = if (code == 21) null else 300L)
                db.withTransaction {
                    db.taskDao().update(updated)
                    db.recordReminderChange(current, updated)
                }
            }
            db.applyPendingReminderChanges({ code, _ -> cancelled.add(code) }, { task ->
                if (task.alarmRequestCode == 12) throw ExactPermissionRequired()
                requests.add(task.alarmRequestCode)
            }) { assertTrue(it is ExactPermissionRequired) }
            assertEquals(setOf(11, 21), cancelled)
            assertEquals(listOf(31), requests)
            assertEquals(1, db.reminderChangeDao().pendingTaskIds().size)
        }, { db ->
            requests.clear()
            repeat(2) { db.enqueueActiveReminders(100) }
            assertEquals(2, db.reminderChangeDao().pendingTaskIds().size)
            db.applyPendingReminderChanges({ code, _ -> cancelled.add(code) },
                { requests.add(it.alarmRequestCode) }) { throw it }
            assertEquals(listOf(12, 31), requests.sorted())
            assertTrue(db.reminderChangeDao().pendingIds().isEmpty())
        })
    }

    @Test fun sixStagesRemainLinkedAndOnlyMissingInstanceIsFlaggedAfterReopen() = runBlocking {
        val payload = ScheduledReminderPayload(1, 1, 1000L, 1)
        reopen({ db ->
            val dao = db.reminderTraceDao()
            val event = ReminderTrace.from(payload, "调度", AlarmMode.EXACT.label, 100L)
            dao.recordSchedule(event, 80L, AlarmMode.EXACT.label)
            dao.record(event.event("广播", "延迟 +100 ms", 1100L))
            dao.record(event.event("校验", "有效", 1110L))
            dao.record(event.event("通知", "已提交系统 · 通知开 · 渠道开 · 铃声开 · 全屏关", 1120L))
            dao.record(event.event("操作", "小睡", 1130L))
            val later = payload.copy(expectedVersion = 2, expectedRemindAtMillis = 2000L, expectedRequestCode = 2)
            dao.recordSchedule(ReminderTrace.from(later, "调度", AlarmMode.EXACT.label, 1200L), 1130L, AlarmMode.EXACT.label)
        }, { db ->
            val dao = db.reminderTraceDao()
            repeat(2) { dao.recordMissedBroadcasts(2200L) }
            val rows = dao.recent()
            assertEquals(listOf("创建", "调度", "广播", "校验", "通知", "操作"),
                rows.filter { it.instance == payload.actionIdentity }.asReversed().map { it.stage })
            assertEquals(2, rows.single { it.stage == "异常" }.version)
            assertEquals(1100L, rows.single { it.stage == "广播" }.happened)
            val taskId = db.insertTaskWithReminder(TaskEntity(title = "不进入诊断", remindAtMillis = 3000L))
            dao.clear()
            assertTrue(dao.recent().isEmpty())
            assertEquals(listOf(taskId), db.reminderChangeDao().pendingTaskIds())
        })
    }
}
