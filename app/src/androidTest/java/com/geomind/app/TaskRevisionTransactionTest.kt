package com.geomind.app

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.TaskWrite
import com.geomind.app.data.TaskWriteConflict
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import com.geomind.app.engine.ReminderDeliveryDecision
import com.geomind.app.engine.ReminderDeliveryGuard
import com.geomind.app.engine.ScheduledReminderPayload
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationInbox
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.service.ShareImports
import com.geomind.app.ui.EditTaskDraft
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
    fun cancelledTaskGuardsQueuedImportsAndDeliveryOnlyResolvesOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val dao = db.taskDao()
            val now = System.currentTimeMillis()
            val task = TaskEntity(title = "班会", deadlineMillis = now + 600_000,
                remindAtMillis = now + 60_000, alarmRequestCode = 19, sourceTimestampMillis = now - 1000)
            val id = dao.insert(task)
            val first = requireNotNull(dao.getById(id))
            val sent = com.geomind.app.data.entity.ReminderResolution.SUBMITTED
            assertEquals(1, dao.resolveReminder(id, first.version, 19, now + 60_000, sent))
            assertEquals(0, dao.resolveReminder(id, first.version, 19, now + 60_000, sent))

            val confirm = com.geomind.app.domain.ConfirmProposalUseCase(
                db, com.geomind.app.data.TaskRepository(db), com.geomind.app.engine.LocalTaskParser()
            )
            val queued = ParsedProposalItem(ProposalAction.CREATE,
                patch = TaskPatch(title = first.title, deadlineMillis = first.deadlineMillis),
                evidenceQuote = "班会", sourceApp = "测试", sourceTimestampMillis = now - 1000)
            val cancel = ParsedProposalItem(ProposalAction.CANCEL, targetTask = dao.getById(id),
                patch = TaskPatch(), evidenceQuote = "班会取消", sourceApp = "测试", sourceTimestampMillis = now)
            confirm(cancel, null, false, null)
            assertTrue(dao.getActiveTasks().isEmpty())
            assertTrue(dao.getProposalTasks().single().cancelledAtMillis != null)
            assertNull(confirm(queued, null, false, null).newTask)
            assertTrue(dao.getActiveTasks().isEmpty())
            assertTrue(dao.getProposalTasks(now + 31 * 86_400_000L).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun confirmationReplayAndStaleEditsPreserveCommittedTask() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val tasks = com.geomind.app.data.TaskRepository(db)
            val confirm = com.geomind.app.domain.ConfirmProposalUseCase(
                db, tasks, com.geomind.app.engine.LocalTaskParser()
            )
            val proposal = ParsedProposalItem(
                action = ProposalAction.CREATE, patch = TaskPatch(title = "图书馆还书"),
                evidenceQuote = "图书馆还书", sourceApp = "测试", sourceTimestampMillis = null
            )
            val first = requireNotNull(confirm(proposal, null, false, null).newTask)
            assertNull(confirm(proposal, null, false, null).newTask)
            assertTrue(tasks.hasReceipt(proposal.operationId))
            assertEquals(first.id, tasks.activeTasks().single().id)
            val saved = requireNotNull(tasks.findTask(first.id))
            val changed = requireNotNull(tasks.toggle(saved))
            assertNull(tasks.toggle(saved))
            assertNull(tasks.delete(saved))
            assertEquals(changed.updatedTask, tasks.findTask(first.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun reminderJournalKeepsThirtyCompleteInstances() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val dao = db.reminderTraceDao()
            for (version in 1..31) {
                val payload = com.geomind.app.engine.ScheduledReminderPayload(5, version, 1000L, version)
                for (stage in listOf("创建","调度","广播","校验","通知","操作"))
                    dao.record(com.geomind.app.data.ReminderTrace.from(payload, stage, "测试"))
            }
            val rows = dao.recent()
            assertEquals(180, rows.size)
            assertEquals(30, rows.groupBy { it.instance }.size)
            assertFalse(rows.any { it.version == 1 })
            dao.clear()
            assertTrue(dao.recent().isEmpty())
        } finally { db.close() }
    }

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
            assertTrue(db.reminderChangeDao().pendingIds().isEmpty())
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
                val sql = db.openHelper.writableDatabase
                // 不能只倒退 user_version；真实 v1 的 tasks 不含 v7 新增的三列。
                sql.execSQL("""CREATE TABLE tasks_v1 (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, detail TEXT NOT NULL,
                    category TEXT NOT NULL, sourceType TEXT NOT NULL, sourceApp TEXT, sourceQuote TEXT,
                    sourceTimestampMillis INTEGER NOT NULL, deadlineMillis INTEGER, remindAtMillis INTEGER,
                    alarmRequestCode INTEGER NOT NULL, placeId INTEGER, placeKeyword TEXT, version INTEGER NOT NULL,
                    isCompleted INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL)""")
                sql.execSQL("""INSERT INTO tasks_v1 SELECT id, title, detail, category, sourceType, sourceApp,
                    sourceQuote, sourceTimestampMillis, deadlineMillis, remindAtMillis, alarmRequestCode, placeId,
                    placeKeyword, version, isCompleted, updatedAtMillis FROM tasks""")
                sql.execSQL("DROP TABLE tasks")
                sql.execSQL("ALTER TABLE tasks_v1 RENAME TO tasks")
                db.taskRevisionDao().insert(revision(taskId, 2).copy(confirmedAtMillis = 1000L))
                // 还原 v1 表和索引，然后构造旧版允许的同版本重复历史。
                sql.execSQL("DROP TABLE legacy_task_revisions")
                sql.execSQL("DROP TABLE task_write_receipts")
                sql.execSQL("DROP TABLE pending_reminder_changes")
                sql.execSQL("DROP TABLE notification_inbox")
                sql.execSQL("DROP TABLE share_import_drafts")
                sql.execSQL("DROP TABLE share_import_sessions")
                sql.execSQL("DROP TABLE reminder_traces")
                sql.execSQL("DROP INDEX index_task_revisions_taskId_version")
                sql.execSQL("""INSERT INTO task_revisions (
                        taskId, version, changeSummary, oldSnapshotJson, newSnapshotJson, evidenceQuote, sourceApp, confirmedAtMillis
                    ) VALUES (?, 2, '较新记录', '旧', '新', '测试', '测试', 2000)""", arrayOf(taskId))
                sql.execSQL("PRAGMA user_version = 1")
                taskId
            }
            val migrated = Room.databaseBuilder(context, GeoMindDatabase::class.java, fixture)
                .addMigrations(GeoMindDatabase.MIGRATION_1_2, GeoMindDatabase.MIGRATION_2_3,
                    GeoMindDatabase.MIGRATION_3_4, GeoMindDatabase.MIGRATION_4_5, GeoMindDatabase.MIGRATION_5_6,
                    GeoMindDatabase.MIGRATION_6_7).build()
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

    @Test
    fun retriesAfterReopenAndAppliesOnlyTheCurrentReminder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "reminder-recovery-${UUID.randomUUID()}.db"
        try {
            val old = withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                val task = TaskEntity(title = "班会", placeKeyword = "东楼", remindAtMillis = 6000L, alarmRequestCode = 42)
                val id = db.taskDao().insert(task)
                val original = task.copy(id = id)
                val move = TaskUpdateEngine.applyManualEdit(
                    original, newPlaceKeyword = "西楼", knownPlaces = emptyList(), nowMillis = 1000
                ).updatedTask
                assertEquals(original.remindAtMillis, move.remindAtMillis)
                assertTrue(db.saveTaskWithRevision(TaskWrite(id, 1, "move"), move, revision(id, 2)))
                original
            }
            val platform = mutableMapOf((old.id to old.alarmRequestCode) to old)
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                val cancel: (Int, Long) -> Unit = { code, id -> platform.remove(id to code) }
                val schedule: (TaskEntity) -> Unit = { platform[it.id to it.alarmRequestCode] = it }
                var failures = 0
                db.applyPendingReminderChanges(cancel, { task ->
                    schedule(task)
                    throw IllegalStateException("Process interrupted after applying alarm")
                }, { failures++ })
                assertEquals(1, failures)
                assertEquals(1, db.reminderChangeDao().pendingIds().size)
                val moved = platform.values.single()
                assertEquals("西楼", moved.placeKeyword)
                val changed = TaskUpdateEngine.applyManualEdit(
                    moved, newRemindAtMillis = 9000L, knownPlaces = emptyList(), nowMillis = 1500
                ).updatedTask
                assertTrue(db.saveTaskWithRevision(TaskWrite(old.id, 2, "reschedule"), changed, revision(old.id, 3)))
                repeat(2) { db.applyPendingReminderChanges(cancel, schedule) { throw it } }
                assertEquals(listOf(changed), platform.values.toList())
                assertTrue(db.reminderChangeDao().pendingIds().isEmpty())
                val payload = ScheduledReminderPayload(old.id, moved.version, 6000L, moved.alarmRequestCode)
                assertTrue(ReminderDeliveryGuard.evaluate(payload, changed) is ReminderDeliveryDecision.Drop)
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun reminderQueueFailureRollsBackTaskHistoryAndReceipt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDatabase(Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()) { db ->
            val original = TaskEntity(title = "提醒", remindAtMillis = 6000L, alarmRequestCode = 17)
            val id = db.taskDao().insert(original)
            val old = original.copy(id = id)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_reminder BEFORE INSERT ON pending_reminder_changes " +
                    "BEGIN SELECT RAISE(ABORT, 'reminder failure'); END"
            )
            val changed = old.copy(version = 2, remindAtMillis = null)
            val failure = runCatching {
                db.saveTaskWithRevision(TaskWrite(id, 1, "queue-failure"), changed, revision(id, 2))
            }.exceptionOrNull()
            assertTrue(failure is SQLiteConstraintException)
            assertEquals(old, db.taskDao().getById(id))
            assertTrue(db.taskRevisionDao().observeRevisionsForTask(id).first().isEmpty())
            assertNull(db.taskWriteReceiptDao().get("queue-failure"))
            db.applyPendingReminderChanges({ _, _ -> error("Canceled old reminder") }, { error("Scheduled reminder") }) { throw it }
        }
    }

    @Test
    fun publicAlarmContainsOnlyGenericText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val extras = TaskReminderScheduler.publicAlarmNotification(context).extras
        assertEquals("知途闹钟", extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertEquals("有事项提醒", extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertNull(extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
    }

    @Test
    fun inboxSurvivesReopenDeduplicatesAndKeepsFailedConfirmations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "notification-inbox-${UUID.randomUUID()}.db"
        val item = ParsedProposalItem(
            ProposalAction.CREATE, patch = TaskPatch(title = "实验", placeKeyword = "图书馆", deadlineMillis = 8000),
            evidenceQuote = "raw message", maskedPreview = "masked", sourceApp = "通知",
            sourceTimestampMillis = 5000
        )
        val time = 5500L
        val key = NotificationInbox.fingerprint("com.example", item.evidenceQuote, time)
        val entry = NotificationInbox.entry(key, "com.example", "测试来源", time, item)
        try {
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) {
                NotificationInbox.publish(it, listOf(entry), time) { true }
            }
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                val inbox = db.notificationInboxDao()
                NotificationInbox.publish(db, listOf(entry), time + 1) { true }
                val restored = requireNotNull(NotificationInbox.restore(db, inbox.pending().single()))
                assertEquals(item.patch, restored.patch)
                assertEquals("masked", restored.evidenceQuote)
                assertEquals(key, restored.operationId)
                NotificationCaptureStore.clearMetrics()
                assertTrue(inbox.containsPending(key))
                val attempt = runCatching {
                    db.withTransaction {
                        db.taskDao().insert(TaskEntity(title = "实验"))
                        inbox.consume(key)
                        error("transaction failure")
                    }
                }
                assertTrue(attempt.isFailure)
                assertTrue(inbox.containsPending(key))
                assertTrue(db.taskDao().getActiveTasks().isEmpty())
                db.withTransaction {
                    db.taskDao().insert(TaskEntity(title = "实验"))
                    inbox.consume(key)
                }
                NotificationInbox.publish(db, listOf(entry), time + 2) { true }
                assertEquals(1, db.taskDao().getActiveTasks().size)
                assertFalse(inbox.containsPending(key))
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun inboxRejectsLateResultsAndKeepsOnlyNewestBoundedRows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDatabase(Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()) { db ->
            val now = System.currentTimeMillis()
            val item = ParsedProposalItem(
                ProposalAction.CREATE, patch = TaskPatch(title = "测试"), evidenceQuote = "fixture",
                sourceApp = "测试", sourceTimestampMillis = null
            )
            val entries = (0..200).map { index ->
                NotificationInbox.entry("burst-$index", "com.example", "", now + index, item)
            }
            NotificationInbox.publish(db, entries, now + 201) { true }
            val inbox = db.notificationInboxDao()
            assertEquals(200, inbox.pending().size)
            assertFalse(inbox.containsPending("burst-0"))
            inbox.clear()

            // 权限在写入中途撤回。落库后复验必须清理这批内容。
            var checks = 0
            NotificationInbox.publish(db, entries.take(1), now + 201) { checks++ == 0 }
            assertTrue(inbox.pending().isEmpty())
            NotificationInbox.publish(db, entries.takeLast(1), now + 201) { false }
            assertTrue(inbox.pending().isEmpty())
        }
    }

    @Test
    fun restoredShareKeepsItsSessionAndExplicitReshareGetsAnother() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "share-session-${UUID.randomUUID()}.db"
        val original = ShareImportSession("share-1", "系统分享文本", "实验安排", null, 100L)
        val proposal = ParsedProposalItem(
            ProposalAction.CREATE, patch = TaskPatch(title = "实验"), evidenceQuote = "实验安排",
            sourceApp = original.source, sourceTimestampMillis = null
        )
        try {
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                assertTrue(db.shareImportDao().insert(original) != -1L)
            }
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                val dao = db.shareImportDao()
                assertEquals(original, dao.next())
                assertEquals(-1L, dao.insert(original))
                ShareImports.finish(db, original.id, listOf(proposal))
                ShareImports.finish(db, original.id, listOf(proposal))
                assertEquals(-1L, dao.insert(original))
                val newShare = original.copy(id = "share-2", createdAt = 200)
                assertTrue(dao.insert(newShare) != -1L)
                assertEquals(newShare, dao.next())
            }
            withDatabase(Room.databaseBuilder(context, GeoMindDatabase::class.java, name).build()) { db ->
                val dao = db.shareImportDao()
                val draft = ShareImports.restore(db, dao.drafts().single())
                assertEquals(original.id, draft.importSessionId)
                assertEquals(proposal.patch, draft.patch)
                ShareImports.finish(db, "share-2", listOf(proposal))
                assertEquals(listOf("share-1:0", "share-2:0"), dao.drafts().map { it.id })
                db.withTransaction {
                    db.taskDao().insert(TaskEntity(title = "实验"))
                    assertEquals(1, dao.consume(draft.operationId))
                }
                assertEquals(listOf("share-2:0"), dao.drafts().map { it.id })
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun editDraftRestoresDateAndClosesWhenTargetWasDeleted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDatabase(Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()) { db ->
            val original = TaskEntity(title = "原题目", detail = "旧备注", remindAtMillis = 1000L)
            val id = db.taskDao().insert(original)
            val task = requireNotNull(db.taskDao().observeTask(id).first())
            val draft = EditTaskDraft(task).let { it.copy(current = it.current.copy(title = "草稿", reminder = 5000L)) }
            val restored = requireNotNull(EditTaskDraft.unpack(draft.pack()))
            assertEquals(draft, restored)
            val rebased = restored.rebase(task.copy(version = 2, detail = "新备注"))
            assertEquals("草稿", rebased.current.title)
            assertEquals("新备注", rebased.current.detail)
            assertEquals(5000L, rebased.current.reminder)
            assertTrue(rebased.conflict)
            db.taskDao().delete(task)
            assertNull(db.taskDao().observeTask(id).first())
        }
    }

    @Test
    fun expiredOrInvalidShareUrisAreNotPassedToOcr() {
        val requested = listOf("content://gallery/okay", "content://gallery/revoked", "file:///invalid")
        val accessed = mutableListOf<String>()
        val readable = ShareImports.readableUris(requested) { uri ->
            accessed += uri
            if (uri.endsWith("revoked")) throw SecurityException()
            true
        }
        assertEquals(listOf("content://gallery/okay"), readable)
        assertEquals(requested.take(2), accessed)
    }

    @Test
    fun androidAlarmIntentsStaySeparateForTheSameTimeAndRequestCode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val task = TaskEntity(id = 31, title = "测试", remindAtMillis = 6000, alarmRequestCode = 7)
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val first = requireNotNull(TaskReminderScheduler.buildReminderPendingIntent(context, task, flags))
        val second = requireNotNull(TaskReminderScheduler.buildReminderPendingIntent(context, task.copy(id = 32), flags))
        try {
            assertFalse(first == second)
            assertEquals(first, TaskReminderScheduler.buildReminderPendingIntent(context, task.copy(version = 2), flags))
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    private suspend fun <T> withDatabase(db: GeoMindDatabase, block: suspend (GeoMindDatabase) -> T): T =
        try { block(db) } finally { db.close() }

    private fun revision(taskId: Long, version: Int) = TaskRevisionEntity(
        taskId = taskId, version = version, changeSummary = "修改", oldSnapshotJson = "旧",
        newSnapshotJson = "新", evidenceQuote = "测试", sourceApp = "测试"
    )
}
