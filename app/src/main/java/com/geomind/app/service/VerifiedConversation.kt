package com.geomind.app.service

import com.geomind.app.diagnostics.Step
import android.app.Notification
import android.os.Build
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.security.MessageDigest

/**
 * No title, group key or sender hint upgrades an envelope into an authorized conversation.
 * Require an Android-ranked conversation whose shortcut agrees with its conversation channel.
 */
internal fun verifiedConversationKey(
    packageName: String, ownerPackage: String?, userSerial: Long, sameUser: Boolean,
    rankedConversation: Boolean, declaredId: String?, rankedId: String?,
    channelConversationId: String?, hasParentChannel: Boolean
): String? {
    if (packageName != ownerPackage || userSerial < 0 || !sameUser || !rankedConversation ||
        !hasParentChannel || declaredId.isNullOrBlank() || declaredId != rankedId ||
        declaredId != channelConversationId) return null
    val scope = "$packageName\u0000$userSerial\u0000$declaredId"
    return MessageDigest.getInstance("SHA-256").digest(scope.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

internal const val UNNAMED_CONVERSATION = "未命名系统会话"

internal data class VerifiedConversation(val key: String, val shortcutLabel: String?) {
    fun displayName(explicitTitle: String?): String =
        explicitTitle ?: safeHeading(shortcutLabel, null) ?: UNNAMED_CONVERSATION
}

internal fun verifiedConversation(
    sbn: StatusBarNotification, rankings: NotificationListenerService.RankingMap?, users: UserManager?,
    trace: com.geomind.app.diagnostics.Token? = null, report: (Step) -> Unit = {}
): VerifiedConversation? {
    fun reject(reason: Step): VerifiedConversation? { report(reason); return null }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return reject(Step.OLD_ANDROID)
    if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return reject(Step.GROUP_SUMMARY)
    val ranking = NotificationListenerService.Ranking()
    val ranked = rankings?.getRanking(sbn.key, ranking) == true
    fun flag(step: Step, yes: Boolean) = com.geomind.app.diagnostics.flowTrace.mark(trace, step, if (yes) 1 else 0)
    flag(Step.RANK, ranked)
    flag(Step.CHAT, ranked && ranking.isConversation)
    flag(Step.SHORTCUT, ranked && ranking.conversationShortcutInfo != null)
    flag(Step.CHANNEL, ranked && !ranking.channel?.conversationId.isNullOrBlank())
    if (!ranked) return reject(Step.NO_RANK)
    if (!ranking.isConversation) return reject(Step.NOT_CONVERSATION)
    val shortcut = ranking.conversationShortcutInfo ?: return reject(Step.NO_SHORTCUT)
    val channel = ranking.channel ?: return reject(Step.NO_CHANNEL)
    val key = verifiedConversationKey(sbn.packageName, shortcut.`package`,
        users?.getSerialNumberForUser(sbn.user) ?: -1, shortcut.userHandle == sbn.user,
        true, sbn.notification.shortcutId, shortcut.id, channel.conversationId,
        !channel.parentChannelId.isNullOrBlank()) ?: return reject(Step.IDENTITY_MISMATCH)
    report(Step.VERIFIED_KEY)
    return VerifiedConversation(key, shortcut.shortLabel?.toString())
}
