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

internal fun verifiedConversationKey(
    sbn: StatusBarNotification, rankings: NotificationListenerService.RankingMap?, users: UserManager?,
    report: (Step) -> Unit = {}
): String? {
    fun reject(reason: Step): String? { report(reason); return null }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return reject(Step.OLD_ANDROID)
    if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return reject(Step.GROUP_SUMMARY)
    val ranking = NotificationListenerService.Ranking()
    if (rankings?.getRanking(sbn.key, ranking) != true) return reject(Step.NO_RANK)
    if (!ranking.isConversation) return reject(Step.NOT_CONVERSATION)
    val shortcut = ranking.conversationShortcutInfo ?: return reject(Step.NO_SHORTCUT)
    val channel = ranking.channel ?: return reject(Step.NO_CHANNEL)
    return verifiedConversationKey(sbn.packageName, shortcut.`package`,
        users?.getSerialNumberForUser(sbn.user) ?: -1, shortcut.userHandle == sbn.user,
        true, sbn.notification.shortcutId, shortcut.id, channel.conversationId,
        !channel.parentChannelId.isNullOrBlank()).also { report(if (it == null) Step.IDENTITY_MISMATCH else Step.VERIFIED_KEY) }
}
