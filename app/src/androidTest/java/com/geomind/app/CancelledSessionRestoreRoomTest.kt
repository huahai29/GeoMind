package com.geomind.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.domain.ConfirmProposalUseCase
import com.geomind.app.engine.CancelledSessionRestore
import com.geomind.app.engine.LocalTaskParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CancelledSessionRestoreRoomTest {
    @Test fun notificationWithoutPendingAuthorizedSourceCannotRestoreAndRevisionKeepsOriginalId() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx, GeoMindDatabase::class.java).build()
        try {
            val now = System.currentTimeMillis()
            val old = TaskEntity(title = "班级篮球比赛", isCompleted = true, cancelledAtMillis = now - 1000,
                version = 2, sourceTimestampMillis = now - 2000, deadlineMillis = now + 3_600_000,
                placeKeyword = "南区篮球场")
            val id = db.taskDao().insert(old)
            val saved = old.copy(id = id)
            val notice = requireNotNull(CancelledSessionRestore.notice("比赛恢复正常举行，时间地点不变。", "测试", now - 500))
                .copy(sourceType = SourceType.NOTIFICATION, targetTask = saved, notificationPackage = "com.tencent.mobileqq",
                    notificationConversationKey = "test-only-key")
            val repo = TaskRepository(db)
            val confirm = ConfirmProposalUseCase(db, repo, LocalTaskParser())
            assertNull(confirm(notice, null, false, null).update)
            assertNull(db.taskWriteReceiptDao().get(notice.operationId))
            assertEquals(saved, repo.findTask(id))

            // Exercise the actual revision transaction separately from Android system authorization.
            val change = requireNotNull(CancelledSessionRestore.apply(notice, saved, now))
            repo.writeTaskRevision(saved, change, notice.evidenceQuote, notice.sourceApp, notice.operationId)
            assertEquals(id, repo.activeTasks().single().id)
            val restored = requireNotNull(repo.findTask(id))
            assertEquals(saved.deadlineMillis, restored.deadlineMillis)
            assertEquals(saved.placeKeyword, restored.placeKeyword)
            assertNull(restored.remindAtMillis)
            assertNull(restored.cancelledAtMillis)
            assertNotNull(db.taskWriteReceiptDao().get(notice.operationId))
            assertNull(CancelledSessionRestore.apply(notice, restored, now))
        } finally {
            db.close()
        }
    }
}
