package com.geomind.app.service

import android.content.Context
import android.util.Log
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.ReminderTraceDao
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal data class AlarmCapabilities(
    val exact: Boolean, val fullScreen: Boolean, val notifications: Boolean,
    val channel: Boolean, val sound: Boolean
) {
    val canPost get() = notifications && channel
    val useFullScreen get() = canPost && fullScreen
    val status get() = "通知" + enabled(notifications) + " · 渠道" + enabled(channel) +
        " · 铃声" + enabled(sound) + " · 全屏" + enabled(fullScreen)
    private fun enabled(value: Boolean) = if (value) "开" else "关"
}

internal fun List<ReminderTrace>.missingBroadcast(now: Long): Boolean {
    val planned = firstOrNull()?.planned ?: return false
    return planned < now && any { it.stage == "调度" } &&
        none { it.stage == "广播" || it.stage == "操作" && it.result == "撤销" }
}

internal fun TaskEntity.alarmPayload() = ScheduledReminderPayload(id, version, requireNotNull(remindAtMillis), alarmRequestCode)

/** 单独的串行写队列。日志失败不能回滚事项事务，也不能耽误系统闹钟调用。 */
internal object AlarmJournal {
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (write in writes) try {
                write()
            } catch (error: Exception) {
                ensureActive()
                Log.w("GeoMindAlarm", "Trace write failed: " + error.javaClass.simpleName)
            }
        }
    }
    private fun enqueue(context: Context, block: suspend (ReminderTraceDao) -> Unit) {
        val app = context.applicationContext
        writes.trySend { block(GeoMindDatabase.getInstance(app).reminderTraceDao()) }
    }

    fun mark(context: Context, payload: ScheduledReminderPayload, stage: String, result: String) {
        val event = ReminderTrace.from(payload, stage, result)
        enqueue(context) { it.record(event) }
    }

    fun scheduled(context: Context, task: TaskEntity, mode: String) {
        val event = ReminderTrace.from(task.alarmPayload(), "调度", mode)
        enqueue(context) { dao ->
            val last = dao.last(task.id, task.alarmRequestCode)
            if (last?.instance != event.instance) dao.record(event.event("创建", "v" + task.version, task.updatedAtMillis))
            else if (last.stage == "调度" && last.result == mode) return@enqueue
            else dao.record(event.event("操作", "重新调度"))
            dao.record(event)
        }
    }

    fun revoke(context: Context, id: Long, code: Int) = enqueue(context) { dao ->
        dao.last(id, code)?.let { dao.record(it.event("操作", "撤销")) }
    }

    fun checkMissed(context: Context) = enqueue(context) { dao ->
        val now = System.currentTimeMillis()
        for (events in dao.recent().groupBy { it.instance }.values) {
            if (events.missingBroadcast(now) && events.none { it.stage == "异常" })
                dao.record(events.first().event("异常", "暂未收到系统广播", now))
        }
    }

    fun clear(context: Context) = enqueue(context) { it.clear() }
}
