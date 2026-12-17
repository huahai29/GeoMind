package com.geomind.app.data

import androidx.room.*
import com.geomind.app.engine.ScheduledReminderPayload
import kotlinx.coroutines.flow.Flow

/** 仅使用本机标识和固定状态码，不保存标题、备注、会话或通知原文。 */
@Entity(tableName = "reminder_traces", indices = [Index("instance")])
data class ReminderTrace(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val instance: String, val taskId: Long, val version: Int, val requestCode: Int,
    val planned: Long, val happened: Long, val stage: String, val result: String
) {
    fun event(stage: String, result: String, now: Long = System.currentTimeMillis()) =
        copy(id = 0, happened = now, stage = stage, result = result)

    companion object {
        fun from(payload: ScheduledReminderPayload, stage: String, result: String, now: Long = System.currentTimeMillis()) =
            ReminderTrace(0, payload.actionIdentity, payload.taskId, payload.expectedVersion, payload.expectedRequestCode,
                payload.expectedRemindAtMillis, now, stage, result)
    }
}

@Dao
interface ReminderTraceDao {
    @Insert suspend fun insert(event: ReminderTrace)

    @Query("SELECT * FROM reminder_traces ORDER BY id DESC")
    fun observe(): Flow<List<ReminderTrace>>

    @Query("SELECT * FROM reminder_traces ORDER BY id DESC")
    suspend fun recent(): List<ReminderTrace>

    @Query("SELECT * FROM reminder_traces WHERE taskId=:taskId AND requestCode=:code ORDER BY id DESC LIMIT 1")
    suspend fun last(taskId: Long, code: Int): ReminderTrace?

    @Query("""DELETE FROM reminder_traces WHERE instance NOT IN
        (SELECT instance FROM reminder_traces GROUP BY instance ORDER BY MAX(id) DESC LIMIT 30)""")
    suspend fun prune()

    @Query("DELETE FROM reminder_traces")
    suspend fun clear()

    @Query("SELECT * FROM reminder_traces WHERE instance=:instance ORDER BY id DESC LIMIT 1")
    suspend fun lastInstance(instance: String): ReminderTrace?

    @Transaction
    suspend fun recordSchedule(event: ReminderTrace, created: Long, requested: String) {
        val last = lastInstance(event.instance)
        if (last == null) {
            insert(event.event("创建", "v" + event.version + " · " + requested, created))
        } else {
            // 授权弹窗和重启可能反复触发同一失败，保留一次即可。
            if (last.stage == "调度" && last.result == event.result &&
                (event.result.startsWith("未调度") || event.result.contains("失败"))) return
            insert(event.event("操作", "重新调度"))
        }
        insert(event)
        prune()
    }

    @Transaction
    suspend fun record(event: ReminderTrace) {
        insert(event)
        prune()
    }
}
