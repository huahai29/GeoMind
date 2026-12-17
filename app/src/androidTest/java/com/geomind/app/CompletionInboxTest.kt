package com.geomind.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ConversationCompletion
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.service.NotificationInbox
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CompletionInboxTest {
    @Test fun queuedFragmentBindsOnlyAfterConfirmationAndNeverPersistsTheLink() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val now = System.currentTimeMillis()
            val pkg = "com.tencent.mobileqq"
            val key = "a".repeat(64)
            val first = LocalTaskParser().parse(
                "明天下午三点进行软件工程课程答辩", "QQ", now, emptyList(), emptyList()
            ).single()
            assertEquals(ProposalAction.CREATE, first.action)
            val second = requireNotNull(ConversationCompletion.fragment(
                "班长：地点在学武楼 B203，每组记得携带纸质报告。", "QQ", now + 1000
            ))
            val entries = listOf(first, second).mapIndexed { i, item ->
                NotificationInbox.entry("test-$i", pkg, "课程群", now + i, item, key)
            }
            NotificationInbox.publish(db, entries, now + 1000) { true }
            val pending = db.notificationInboxDao().pending().sortedBy { it.receivedAt }
            val creation = requireNotNull(NotificationInbox.restore(db, pending.first()))
            val fragment = requireNotNull(NotificationInbox.restore(db, pending.last()))
            val links = ConversationCompletion()
            val task = TaskEntity(
                id = 1L, title = requireNotNull(creation.patch.title), sourceTimestampMillis = now,
                deadlineMillis = creation.patch.deadlineMillis, remindAtMillis = now + 60_000
            )
            assertNull(links.resolve(fragment, listOf(task), now + 1000).targetTask)
            links.remember(creation, task, now + 1000)
            val suggestion = links.resolve(fragment, listOf(task), now + 1000)
            assertEquals(ProposalAction.UPDATE, suggestion.action)
            val updated = TaskUpdateEngine.applyProposalUpdate(task, suggestion, emptyList(), now + 1000).updatedTask
            assertEquals("学武楼 B203", updated.placeKeyword)
            assertEquals("每组记得携带纸质报告", updated.detail)
            assertEquals(task.deadlineMillis, updated.deadlineMillis)
            assertEquals(task.remindAtMillis, updated.remindAtMillis)
            assertNull(NotificationInbox.restore(db, pending.last())?.targetTask)
        } finally {
            db.close()
        }
    }
}
