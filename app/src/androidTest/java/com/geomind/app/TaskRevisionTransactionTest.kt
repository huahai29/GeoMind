package com.geomind.app

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskWrite
import com.geomind.app.data.TaskWriteConflict
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TaskRevisionTransactionTest {
    @Test
    fun revisionFailureRollsBackTaskUpdate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val initial = TaskEntity(title = "物理实验", placeKeyword = "三教204", remindAtMillis = 5000L)
            val id = db.taskDao().insert(initial)
            val old = initial.copy(id = id)
            val updated = old.copy(placeKeyword = "实验楼B301", remindAtMillis = 6000L, version = 2)
            val revision = TaskRevisionEntity(
                taskId = id,
                version = 2,
                changeSummary = "换教室",
                oldSnapshotJson = "三教204",
                newSnapshotJson = "实验楼B301",
                evidenceQuote = "改到实验楼B301",
                sourceApp = "测试"
            )
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_revision BEFORE INSERT ON task_revisions " +
                    "BEGIN SELECT RAISE(ABORT, 'revision failure'); END"
            )
            val failure = runCatching {
                db.saveTaskWithRevision(TaskWrite(id, 1, "revision-failure"), updated, revision)
            }.exceptionOrNull()
            assertTrue(failure is SQLiteConstraintException)
            assertEquals(old, db.taskDao().getById(id))
            assertTrue(db.taskRevisionDao().observeRevisionsForTask(id).first().isEmpty())
            assertNull(db.taskWriteReceiptDao().get("revision-failure"))
        } finally {
            db.close()
        }
    }

    @Test
    fun receiptFailureRollsBackBothTaskAndHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDatabase(Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()) { db ->
            val original = TaskEntity(title = "班会", remindAtMillis = 5000L)
            val id = db.taskDao().insert(original)
            val old = original.copy(id = id)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_receipt BEFORE INSERT ON task_write_receipts " +
                    "BEGIN SELECT RAISE(ABORT, 'receipt failure'); END"
            )
            val attempted = old.copy(version = 2, remindAtMillis = null)
            val failure = runCatching {
                db.saveTaskWithRevision(TaskWrite(id, 1, "receipt-failure"), attempted, revision(id, 2))
            }.exceptionOrNull()
            assertTrue(failure is SQLiteConstraintException)
            assertEquals(old, db.taskDao().getById(id))
            assertTrue(db.taskRevisionDao().observeRevisionsForTask(id).first().isEmpty())
            assertNull(db.taskWriteReceiptDao().get("receipt-failure"))
        }
    }

    @Test
    fun duplicateOperationAndOldVersionCannotWriteTwiceThenUpdatesReachVersion50() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDatabase(Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()) { db ->
            val initial = TaskEntity(title = "物理实验", placeKeyword = "三教204")
            val id = db.taskDao().insert(initial)
            val first = initial.copy(id = id, version = 2, placeKeyword = "实验楼B301")
            val write = TaskWrite(id, 1, "same-operation")
            assertTrue(db.saveTaskWithRevision(write, first, revision(id, 2)))
            assertFalse(db.saveTaskWithRevision(write, first, revision(id, 2)))
            val stale = first.copy(placeKeyword = "图书馆")
            assertTrue(runCatching {
                db.saveTaskWithRevision(TaskWrite(id, 1, "other-operation"), stale, revision(id, 2))
            }.exceptionOrNull() is TaskWriteConflict)
            assertEquals(first, db.taskDao().getById(id))
            assertNull(db.taskWriteReceiptDao().get("other-operation"))
            assertEquals(1, db.taskRevisionDao().observeRevisionsForTask(id).first().size)
            for (version in 3..50) {
                assertTrue(db.saveTaskWithRevision(
                    TaskWrite(id, version - 1, "operation-$version"),
                    first.copy(version = version, detail = "版本 $version"),
                    revision(id, version)
                ))
            }
            assertEquals(50, db.taskDao().getById(id)?.version)
            assertEquals((50 downTo 2).toList(), db.taskRevisionDao().observeRevisionsForTask(id).first().map { it.version })
        }
    }

    @Test
    fun upgradingVersionOnePreservesEveryHistoryRowWhileEnforcingUniqueVersions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = "task-history-fixture-${UUID.randomUUID()}.db"
        try {
            val task = TaskEntity(title = "班会", version = 2, remindAtMillis = 6000L)
            val id = withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, fixture).build()) { db ->
                val taskId = db.taskDao().insert(task)
                db.taskRevisionDao().insert(revision(taskId, 2).copy(confirmedAtMillis = 1000L))
                val sql = db.openHelper.writableDatabase
                // 还原 v1 表和索引，然后构造旧版允许的同版本重复历史。
                sql.execSQL("DROP TABLE legacy_task_revisions")
                sql.execSQL("DROP TABLE task_write_receipts")
                sql.execSQL("DROP INDEX index_task_revisions_taskId_version")
                sql.execSQL("""INSERT INTO task_revisions (
                        taskId, version, changeSummary, oldSnapshotJson, newSnapshotJson, evidenceQuote, sourceApp, confirmedAtMillis
                    ) VALUES (?, 2, '较新记录', '旧', '新', '测试', '测试', 2000)""", arrayOf(taskId))
                sql.execSQL("PRAGMA user_version = 1")
                taskId
            }
            val migrated = Room.databaseBuilder(context, GeoMindDatabase::class.java, fixture)
                .addMigrations(GeoMindDatabase.MIGRATION_1_2).build()
            withDatabase(migrated) { db ->
                assertEquals(task.copy(id = id), db.taskDao().getById(id))
                val history = db.taskRevisionDao().observeRevisionsForTask(id).first()
                assertEquals(listOf("较新记录", "修改"), history.map { it.changeSummary })
                assertEquals(listOf(2000L, 1000L), history.map { it.confirmedAtMillis })
                assertTrue(runCatching { db.taskRevisionDao().insert(revision(id, 2)) }
                    .exceptionOrNull() is SQLiteConstraintException)
                assertEquals(2, db.taskRevisionDao().observeRevisionsForTask(id).first().size)
            }
        } finally {
            context.deleteDatabase(fixture)
        }
        Unit
    }

    private suspend fun <T> withDatabase(db: GeoMindDatabase, block: suspend (GeoMindDatabase) -> T): T =
        try { block(db) } finally { db.close() }

    private fun revision(taskId: Long, version: Int) = TaskRevisionEntity(
        taskId = taskId, version = version, changeSummary = "修改", oldSnapshotJson = "旧",
        newSnapshotJson = "新", evidenceQuote = "测试", sourceApp = "测试"
    )
}
