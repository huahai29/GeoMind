package com.geomind.app.service

import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.ShareImportDraft
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.engine.ParsedProposalItem
import org.json.JSONArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object ShareImports {
    private const val MAX_PENDING_AGE = 24 * 60 * 60 * 1000L
    const val MAX_SHARED_TEXT = 64_000

    fun imageUris(session: ShareImportSession): List<String> {
        val raw = session.imageUris ?: return emptyList()
        val items = JSONArray(raw)
        return (0 until items.length()).map(items::getString)
    }

    fun readableUris(uris: List<String>, canRead: (String) -> Boolean): List<String> = uris.filter { uri ->
        if (!uri.startsWith("content://")) return@filter false
        try {
            canRead(uri)
        } catch (e: SecurityException) {
            false
        } catch (e: java.io.IOException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    fun isExpired(session: ShareImportSession, now: Long = System.currentTimeMillis()): Boolean =
        now - session.createdAt >= MAX_PENDING_AGE

    suspend fun finish(
        db: GeoMindDatabase, sessionId: String, proposals: List<ParsedProposalItem>, allowed: () -> Boolean = { true }
    ) {
        db.withTransaction {
            if (!allowed()) throw CancellationException("分享授权已撤销")
            val dao = db.shareImportDao()
            if (dao.complete(sessionId) != 1) return@withTransaction
            dao.insertDrafts(proposals.mapIndexed { index, proposal ->
                ShareImportDraft("$sessionId:$index", sessionId, NotificationInbox.encode(proposal, keepEvidence = true))
            })
            dao.trimCompleted()
            currentCoroutineContext().ensureActive()
            if (!allowed()) throw CancellationException("分享授权已撤销")
        }
    }

    suspend fun restore(db: GeoMindDatabase, draft: ShareImportDraft): ParsedProposalItem =
        NotificationInbox.decode(db, draft.id, draft.payload).copy(importSessionId = draft.sessionId)
}
