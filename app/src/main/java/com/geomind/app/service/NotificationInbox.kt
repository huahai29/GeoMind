package com.geomind.app.service

import androidx.room.withTransaction
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.data.entity.NotificationInboxEntry
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.engine.PatchField
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal object NotificationInbox {
    const val RETENTION_MS = 7 * 24 * 60 * 60 * 1000L

    fun fingerprint(packageName: String, text: String, receivedAt: Long, conversationKey: String? = null): String {
        val parts = JSONArray().put(packageName).put(text).put(receivedAt)
        if (conversationKey != null) parts.put(conversationKey)
        val key = parts.toString()
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private class CaptureRevoked : RuntimeException()

    suspend fun publish(
        db: GeoMindDatabase,
        entries: List<NotificationInboxEntry>,
        now: Long,
        onInserted: (List<NotificationInboxEntry>) -> Unit = {},
        allowed: () -> Boolean
    ): Int? {
        return try {
            db.withTransaction {
                if (!allowed()) return@withTransaction null
                val inbox = db.notificationInboxDao()
                val inserted = entries.filter { inbox.insert(it) != -1L }
                inbox.prune(now - RETENTION_MS)
                // Roll back the whole write (including pruning) when consent changes mid-transaction.
                currentCoroutineContext().ensureActive()
                if (!allowed()) throw CaptureRevoked()
                onInserted(inserted)
                currentCoroutineContext().ensureActive()
                inserted.size
            }
        } catch (_: CaptureRevoked) {
            null // Expected discard, not an offline retry.
        }
    }

    fun entry(
        id: String, packageName: String, title: String, receivedAt: Long, proposal: ParsedProposalItem,
        conversationKey: String? = null
    ): NotificationInboxEntry = NotificationInboxEntry(id, packageName, title, receivedAt, encode(proposal), conversationKey)

    internal fun encode(proposal: ParsedProposalItem, keepEvidence: Boolean = false): String {
        val patch = proposal.patch
        val payload = JSONObject().apply {
            put("action", proposal.action.name)
            put("targetId", proposal.targetTask?.id)
            put("targetVersion", proposal.targetTask?.version)
            put("candidates", JSONArray(proposal.candidates.map { it.id }))
            put("title", patch.title)
            put("detailAppend", patch.detailAppend)
            put("detailReplace", patch.detailReplace)
            put("category", patch.category?.name)
            put("deadline", patch.deadlineMillis)
            put("place", patch.placeKeyword)
            put("pendingAction", proposal.pendingAction?.name)
            if (keepEvidence) put("subject", proposal.subject)
            put("placeId", patch.placeId)
            put("reminderOffset", patch.reminderOffsetMillis)
            put("clear", JSONArray(patch.clear.map { it.name }))
            put("source", proposal.sourceApp)
            put("sentAt", proposal.sourceTimestampMillis)
            put("referenceAt", proposal.referenceTimestampMillis)
            put("masked", proposal.maskedPreview)
            if (keepEvidence) put("evidence", proposal.evidenceQuote)
            if (keepEvidence) put("summary", proposal.changeSummary)
            put("type", proposal.sourceType.name)
            put("layer", proposal.routeLayer)
            put("timeUncertain", proposal.timeUncertain)
        }
        return payload.toString()
    }

    suspend fun restore(db: GeoMindDatabase, entry: NotificationInboxEntry): ParsedProposalItem? {
        val raw = entry.payload ?: return null
        return decode(db, entry.id, raw).copy(
            sourceType = SourceType.NOTIFICATION,
            notificationPackage = entry.packageName,
            notificationTitle = entry.notificationTitle,
            notificationConversationKey = entry.conversationKey
        )
    }

    internal suspend fun decode(db: GeoMindDatabase, id: String, raw: String): ParsedProposalItem {
        val item = JSONObject(raw)
        val target = item.longOrNull("targetId")?.let { db.taskDao().getById(it) }
        val expectedVersion = item.optInt("targetVersion", target?.version ?: 1)
        val candidates = item.getJSONArray("candidates")
        return ParsedProposalItem(
            action = ProposalAction.valueOf(item.getString("action")),
            targetTask = target?.copy(version = expectedVersion),
            patch = TaskPatch(
                title = item.stringOrNull("title"),
                detailAppend = item.stringOrNull("detailAppend"),
                detailReplace = item.stringOrNull("detailReplace"),
                category = item.stringOrNull("category")?.let(TaskCategory::valueOf),
                deadlineMillis = item.longOrNull("deadline"),
                placeKeyword = item.stringOrNull("place"),
                placeId = item.longOrNull("placeId"),
                reminderOffsetMillis = item.longOrNull("reminderOffset"),
                clear = item.optJSONArray("clear")?.let { array ->
                    (0 until array.length()).map { PatchField.valueOf(array.getString(it)) }.toSet()
                }.orEmpty()
            ),
            subject = item.stringOrNull("subject"),
            pendingAction = item.stringOrNull("pendingAction")?.let(ProposalAction::valueOf),
            timeUncertain = item.optBoolean("timeUncertain"),
            changeSummary = item.stringOrNull("summary"),
            evidenceQuote = item.stringOrNull("evidence") ?: item.getString("masked"),
            maskedPreview = item.getString("masked"),
            sourceApp = item.getString("source"),
            sourceTimestampMillis = item.longOrNull("sentAt"),
            referenceTimestampMillis = item.longOrNull("referenceAt"),
            routeLayer = item.getString("layer"),
            sourceType = item.stringOrNull("type")?.let(SourceType::valueOf) ?: SourceType.SHARE_OCR,
            candidates = (0 until candidates.length()).mapNotNull {
                db.taskDao().getById(candidates.getLong(it))?.takeUnless { task -> task.isCompleted }
            },
            operationId = id
        )
    }

    private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)
}
