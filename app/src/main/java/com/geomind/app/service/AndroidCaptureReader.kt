package com.geomind.app.service

import com.geomind.app.diagnostics.*
import android.app.Notification
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FourFieldNotificationInput
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.splitMessages

/** The only Android notification body reader. Call read under the store's whitelist monitor. */
internal object AndroidCaptureReader {
    fun candidate(notification: Notification, pkg: String, config: NotificationWhitelistConfig): String? {
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        return notification.extras?.let { conversationTitle(it, pkg, config) }
    }

    fun read(
        notification: Notification,
        pkg: String,
        postTimeMillis: Long,
        config: NotificationWhitelistConfig,
        guard: CaptureGuard,
        conversationKey: String? = null,
        trace: Token? = null,
        discover: (String?) -> Unit
    ): List<FourFieldNotificationInput>? {
        if (!config.isPackageAllowed(pkg)) return null
        val extras = notification.extras ?: run { flowTrace.mark(trace, Step.NO_EXTRAS); return null }
        val summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
        val conversation = extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE)
        val hidden = extras.containsKey("android.hiddenConversationTitle")
        // Only inspect metadata keys. Extracting MessagingStyle here would also read messages.
        val fields = CaptureMetadata(pkg, summary, conversation, extras.containsKey(Notification.EXTRA_TITLE),
            extras.containsKey(Notification.EXTRA_TITLE_BIG), isMessagingStyle(extras) && (conversation || hidden),
            extras.containsKey(Notification.EXTRA_SUB_TEXT))
        val title = candidate(notification, pkg, config)
        if (trace != null && !summary) {
            if (conversationKey != null && title.isNullOrBlank()) flowTrace.mark(trace, Step.MISSING_TITLE)
            if (!config.allowsCapture(pkg, conversationKey)) flowTrace.mark(trace, Step.DENIED_CONVERSATION)
        }
        return guard.read(fields, title, config, discover, conversationKey) {
            if (trace != null) {
                val keys = listOf(Notification.EXTRA_MESSAGES, Notification.EXTRA_BIG_TEXT,
                    Notification.EXTRA_TEXT_LINES, Notification.EXTRA_TEXT)
                flowTrace.mark(trace, Step.BODY_MASK, keys.indices.sumOf { if (extras.containsKey(keys[it])) 1 shl it else 0 })
            }
            val authorizedTitle = title ?: trustedConversationTitle(
                extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
                extras.getCharSequence("android.hiddenConversationTitle")?.toString(),
                extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(), isMessagingStyle(extras))
            readNotificationInput(notification, pkg, authorizedTitle, postTimeMillis, conversationKey)
        }
    }

    private fun isMessagingStyle(extras: Bundle): Boolean =
        extras.containsKey(Notification.EXTRA_MESSAGES) || extras.containsKey("android.hiddenConversationTitle") ||
            extras.getString(Notification.EXTRA_TEMPLATE) == Notification.MessagingStyle::class.java.name

    private fun conversationTitle(extras: Bundle, pkg: String, config: NotificationWhitelistConfig): String? {
        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val hidden = extras.getCharSequence("android.hiddenConversationTitle")?.toString()
        val title by lazy { extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() }
        // Preserve title information for app-wide captures, including ordinary SMS.
        if (FollowedChatApp.forPackage(pkg) == null && config.isAppWide(pkg)) {
            return conversation ?: hidden ?: title
        }
        // A sender or preview in EXTRA_TITLE is not an independently identifiable chat.
        if (FollowedChatApp.forPackage(pkg) != null) {
            if (safeHeading(conversation, hidden) == null) return null
            return trustedConversationTitle(conversation, hidden, null, true)
        }
        return trustedConversationTitle(conversation, hidden, title, isMessagingStyle(extras))
    }

    private fun readNotificationInput(
        notification: Notification,
        packageName: String,
        title: String?,
        postTimeMillis: Long,
        conversationKey: String?
    ): List<FourFieldNotificationInput>? {
        val extras = notification.extras ?: return null

        // 四字段全量提取
        val messagingStyle = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()
        val messages = messagingStyle?.messages.orEmpty().filter { !it.text.isNullOrBlank() }
        val messageList = messages.map { it.text?.toString()?.trim().orEmpty() to it.timestamp }

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString() }
            .orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        val base = FourFieldNotificationInput(
            packageName = packageName, title = title, text = text, bigText = bigText,
            textLines = textLines, postTimeMillis = postTimeMillis, conversationKey = conversationKey
        )
        return base.splitMessages(messageList)
    }
}
