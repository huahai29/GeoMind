package com.geomind.app.service

import com.geomind.app.engine.NotificationWhitelistConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class CaptureMetadata(
    val pkg: String, val summary: Boolean, val conversation: Boolean = false, val title: Boolean = false,
    val bigTitle: Boolean = false, val styleConversation: Boolean = false, val subText: Boolean = false
)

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
        discover(title)
        if (!config.allowsNotification(meta.pkg, title, conversationKey)) {
            state.update { it.copy(blocked = it.blocked + 1).record(meta, "未授权拦截") }
            return null
        }
        // 在唯一的正文读取入口计数，元数据探测不算读取。
        observeRead(config.allowsNotification(meta.pkg, title, conversationKey))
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

internal data class CaptureTicket(val generation: Long, val pkg: String, val title: String?, val conversationKey: String? = null) {
    fun valid(current: Long, access: Boolean, config: NotificationWhitelistConfig, connectionCurrent: Boolean) =
        generation == current && access && connectionCurrent && config.allowsNotification(pkg, title, conversationKey)
}

internal class RebindThrottle {
    private var last: Long? = null
    fun request(now: Long, granted: Boolean, connected: Boolean, manual: Boolean = false): Boolean {
        val interval = if (manual) 2_000L else 30_000L
        if (!granted || connected || last?.let { now - it < interval } == true) return false
        last = now
        return true
    }
}
