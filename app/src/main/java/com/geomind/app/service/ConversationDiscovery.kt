package com.geomind.app.service

import com.geomind.app.engine.cleanConversationTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class DiscoverySlot(val app: String, val pkg: String, val user: Any, val notification: String)

internal fun safeHeading(explicit: String?, hidden: String?): String? {
    val title = trustedConversationTitle(explicit, hidden, null, true) ?: return null
    return cleanConversationTitle(title).takeIf {
        it.length in 2..48 && it.none(Char::isISOControl) &&
            !Regex("""[:：|｜]|验证码|https?://|\d{6,}""").containsMatchIn(it)
    }
}

// No conversion to a grant. Keys are memory-only notification slots.
internal class PendingHeadings {
    private val items = MutableStateFlow<Map<DiscoverySlot, String>>(emptyMap())
    val titles = items.asStateFlow()

    @Synchronized fun update(slot: DiscoverySlot, title: String?, verified: Boolean, summary: Boolean) {
        if (summary) return
        val next = items.value - slot
        items.value = if (verified || title == null) next
            else (next + (slot to title)).entries.toList().takeLast(80).associate { it.toPair() }
    }

    @Synchronized fun retain(apps: Set<String>) {
        items.value = items.value.filterKeys { it.app in apps }
    }
}

internal val pendingHeadings = PendingHeadings()

internal fun inspectHeading(entry: android.service.notification.StatusBarNotification, key: String?,
    trace: com.geomind.app.diagnostics.Token?) {
    val app = com.geomind.app.engine.FollowedChatApp.forPackage(entry.packageName) ?: return
    val notification = entry.notification
    val summary = notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
    com.geomind.app.diagnostics.flowTrace.mark(trace, com.geomind.app.diagnostics.Step.SUMMARY, if (summary) 1 else 0)
    if (summary) return
    val extras = notification.extras
    val title = safeHeading(extras?.getCharSequence("android.conversationTitle")?.toString(),
        extras?.getCharSequence("android.hiddenConversationTitle")?.toString())
    val slot = DiscoverySlot(app.appId, entry.packageName, entry.user, entry.key)
    pendingHeadings.update(slot, title, key != null, false)
    com.geomind.app.diagnostics.flowTrace.mark(trace, com.geomind.app.diagnostics.Step.SAFE_TITLE, if (title == null) 0 else 1)
    com.geomind.app.diagnostics.flowTrace.mark(trace, com.geomind.app.diagnostics.Step.PENDING,
        pendingHeadings.titles.value.keys.count { it.app == app.appId })
}
