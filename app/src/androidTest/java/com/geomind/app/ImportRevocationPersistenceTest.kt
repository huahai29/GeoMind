package com.geomind.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.service.ImportCaptureGate
import com.geomind.app.service.ShareImports
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportRevocationPersistenceTest {
    @Test fun revocationDuringDraftTransactionRollsBackAndAllowsExplicitOfflineRetry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, GeoMindDatabase::class.java).build()
        try {
            val dao = db.shareImportDao()
            dao.insert(ShareImportSession("fixture", "分享文本", "合成文本", null, 1))
            val proposal = ParsedProposalItem(ProposalAction.CREATE, patch = TaskPatch(title = "合成待办"),
                evidenceQuote = "合成文本", sourceApp = "导入", sourceTimestampMillis = null)
            val gate = ImportCaptureGate()
            val ticket = gate.ticket(allowCloud = true)
            var checks = 0
            assertNull(gate.run(ticket) {
                ShareImports.finish(db, "fixture", listOf(proposal)) {
                    if (++checks == 2) gate.invalidate()
                    gate.isCurrent(ticket)
                }
            })
            assertEquals(2, checks)
            assertTrue(dao.drafts().isEmpty())
            assertEquals("合成文本", dao.next()?.sharedText)
            ShareImports.finish(db, "fixture", listOf(proposal))
            assertNull(dao.next())
            assertEquals(1, dao.drafts().size)
        } finally {
            db.close()
        }
    }
}
