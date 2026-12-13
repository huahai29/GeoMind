package com.geomind.app

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
            val failure = runCatching { db.saveTaskWithRevision(updated, revision) }.exceptionOrNull()
            assertTrue(failure is SQLiteConstraintException)
            assertEquals(old.copy(version = 2), db.taskDao().getById(id))
            assertTrue(db.taskRevisionDao().observeRevisionsForTask(id).first().isEmpty())
        } finally {
            db.close()
        }
    }
}
