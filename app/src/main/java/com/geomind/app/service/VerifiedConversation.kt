package com.geomind.app.service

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
    sbn: StatusBarNotification, rankings: NotificationListenerService.RankingMap?, users: UserManager?
): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
    val ranking = NotificationListenerService.Ranking()
    if (rankings?.getRanking(sbn.key, ranking) != true || !ranking.isConversation) return null
    val shortcut = ranking.conversationShortcutInfo ?: return null
    val channel = ranking.channel ?: return null
    return verifiedConversationKey(sbn.packageName, shortcut.`package`,
        users?.getSerialNumberForUser(sbn.user) ?: -1, shortcut.userHandle == sbn.user,
        true, sbn.notification.shortcutId, shortcut.id, channel.conversationId,
        !channel.parentChannelId.isNullOrBlank())
}
