package com.geomind.app.service

import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.cleanConversationTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class CaptureMetadata(
    val pkg: String, val summary: Boolean, val conversation: Boolean = false, val title: Boolean = false,
    val bigTitle: Boolean = false, val styleConversation: Boolean = false, val subText: Boolean = false
)

/**
 * A MessagingStyle heading can identify a sender rather than the conversation.
 * Never downgrade conflicting or generic conversation keys to that heading.
 * Preserve the raw count suffix: the extractor still needs it to identify previews.
 */
internal fun trustedConversationTitle(
    conversation: String?, hiddenConversation: String?, title: String?, messagingStyle: Boolean
): String? {
    val explicit = listOfNotNull(conversation, hiddenConversation).filter { it.isNotBlank() }
    if (explicit.isNotEmpty()) {
        val identity = explicit.map(::cleanConversationTitle).distinct().singleOrNull()
        return explicit.first().takeUnless { identity.isNullOrEmpty() }
    }
    if (messagingStyle) return null
    return title?.takeIf { cleanConversationTitle(it).isNotEmpty() }
}

internal data class GuardRecord(val time: Long, val fields: CaptureMetadata, val result: String)
internal data class PrivacyCounts(
    val authorized: Int = 0, val blocked: Int = 0, val summaries: Int = 0,
    val reads: Int = 0, val unauthorizedReads: Int = 0, val sends: Int = 0, val unauthorizedSends: Int = 0,
    val diagnostic: Boolean = false, val records: List<GuardRecord> = emptyList()
)

internal class CaptureGuard {
    private val state = MutableStateFlow(PrivacyCounts())
    val counts = state.asStateFlow()
    fun diagnostics(enabled: Boolean) = state.update {
        it.copy(diagnostic = enabled, records = if (enabled) it.records else emptyList())
    }
    fun clear() { state.value = PrivacyCounts() }

    private fun PrivacyCounts.record(meta: CaptureMetadata, label: String) =
        if (diagnostic) copy(records = (listOf(GuardRecord(System.currentTimeMillis(), meta, label)) + records).take(30)) else this

    fun <T> read(
        meta: CaptureMetadata, title: String?, config: NotificationWhitelistConfig,
        discover: (String?) -> Unit, conversationKey: String? = null, reader: () -> T?
    ): T? {
        if (!config.isPackageAllowed(meta.pkg)) return null
        if (meta.summary) {
            state.update { it.copy(summaries = it.summaries + 1).record(meta, "汇总跳过") }
            return null
        }
        // Candidate discovery cannot update this capture's immutable authorization snapshot.
        if (conversationKey != null && !title.isNullOrBlank()) discover(title)
        if (!config.allowsCapture(meta.pkg, conversationKey)) {
            state.update { it.copy(blocked = it.blocked + 1).record(meta, "未授权拦截") }
            return null
        }
        // 在唯一的正文读取入口计数，元数据探测不算读取。
        observeRead(config.allowsCapture(meta.pkg, conversationKey))
        val result = reader()
        state.update { it.copy(authorized = it.authorized + 1).record(meta, "已授权解析") }
        return result
    }

    internal fun observeRead(authorized: Boolean) = state.update {
        it.copy(reads = it.reads + 1, unauthorizedReads = it.unauthorizedReads + if (authorized) 0 else 1)
    }

    fun observeSend(authorized: Boolean) = state.update {
        it.copy(sends = it.sends + 1, unauthorizedSends = it.unauthorizedSends + if (authorized) 0 else 1)
    }
}

internal data class CaptureTicket(val generation: Long, val pkg: String, val conversationKey: String?) {
    fun valid(current: Long, access: Boolean, config: NotificationWhitelistConfig, connectionCurrent: Boolean) =
        generation == current && access && connectionCurrent && config.allowsCapture(pkg, conversationKey)
}

internal class RebindThrottle {
    private var last: Long? = null
    private var lastManual: Long? = null
    fun reset() { last = null; lastManual = null }

    fun foreground() { last = null }

    fun stillWaiting(startedAt: Long, granted: Boolean, connected: Boolean) =
        granted && !connected && last == startedAt

    fun request(now: Long, granted: Boolean, connected: Boolean, manual: Boolean = false): Boolean {
        val cooldown = if (manual) 2_000L else 30_000L
        if (!granted || connected || (if (manual) lastManual else last)?.let { now - it < cooldown } == true) return false
        if (manual) lastManual = now
        last = now
        return true
    }
}
