package com.geomind.app.data

import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.data.entity.ShareImportDraft
import com.geomind.app.data.entity.ShareImportSession
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.service.NotificationInbox
import com.geomind.app.service.ShareImports

internal class DraftRepository @javax.inject.Inject constructor(private val db: GeoMindDatabase) {
    private val notifications = db.notificationInboxDao()
    private val shares = db.shareImportDao()

    fun observeNotifications() = notifications.observePending()
    suspend fun notifications() = notifications.pending()
    suspend fun restore(entry: NotificationInboxEntry) = NotificationInbox.restore(db, entry)
    suspend fun consumeNotification(id: String) = notifications.consume(id)

    fun observeDrafts() = shares.observeDrafts()
    suspend fun drafts() = shares.drafts()
    suspend fun restore(entry: ShareImportDraft) = ShareImports.restore(db, entry)
    suspend fun consume(id: String) = shares.consume(id)
    suspend fun insert(session: ShareImportSession) = shares.insert(session)
    suspend fun next() = shares.next()
    suspend fun finish(id: String, items: List<ParsedProposalItem>, allowed: () -> Boolean) =
        ShareImports.finish(db, id, items, allowed)
}
