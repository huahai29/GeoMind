package com.geomind.app.service

import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Metric
import com.geomind.app.performance.Outcome
import android.content.Context
import android.util.Log
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.ReminderTraceDao
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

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

    // goAsync 的生命周期结束后进程可能马上被回收。只在投递完成后限时等待，绝不让诊断阻塞响铃。
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        if (writes.trySend { done.complete(Unit) }.isSuccess)
            withTimeoutOrNull(500L) { done.await() }
    }

    fun mark(context: Context, payload: ScheduledReminderPayload, stage: String, result: String,
             happened: Long = System.currentTimeMillis()) {
        val event = ReminderTrace.from(payload, stage, result, happened)
        when (stage) {
            "广播" -> Diagnostics.record(Metric.BROADCAST, happened - event.planned)
            "通知" -> Diagnostics.record(Metric.POST, outcome =
                if (result.startsWith("已提交系统")) Outcome.OK else Outcome.FAILED)
        }
        enqueue(context) { it.record(event) }
    }

    fun scheduled(context: Context, task: TaskEntity, result: String, requested: String) {
        val event = ReminderTrace.from(task.alarmPayload(), "调度", result)
        enqueue(context) { it.recordSchedule(event, task.updatedAtMillis, requested) }
    }

    fun revoke(context: Context, id: Long, code: Int) = enqueue(context) { dao ->
        val last = dao.last(id, code) ?: return@enqueue
        if (last.stage != "操作" || last.result != "撤销") dao.record(last.event("操作", "撤销"))
    }

    fun checkMissed(context: Context) = enqueue(context) { dao ->
        dao.recordMissedBroadcasts(System.currentTimeMillis())
    }

    fun clear(context: Context) = enqueue(context) { it.clear() }
}

internal suspend fun ReminderTraceDao.recordMissedBroadcasts(now: Long) {
    for (events in recent().groupBy { it.instance }.values) {
        if (events.missingBroadcast(now) && events.none { it.stage == "异常" })
            record(events.first().event("异常", "暂未收到系统广播", now))
    }
}
