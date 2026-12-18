package com.geomind.app.engine

import com.geomind.app.data.entity.SourceType

/** 精细化 App 粒度与对话框级隐私白名单配置 */
data class NotificationWhitelistConfig(
    val masterListenEnabled: Boolean = true,
    val enabledAppIds: Set<String> = MonitoredAppCatalog.defaultEnabledAppIds(),
    val followedConversations: Map<FollowedChatApp, Set<FollowedConversation>> = emptyMap(),
    val appConversations: Map<String, Set<FollowedConversation>> = emptyMap(),
    val customApps: List<CustomMonitoredApp> = emptyList(),
    val dynamicDefaultSmsPackage: String? = null,
    // 用户明确移出的精确对话优先于任何关键词；重新精确加入时才移除这条例外。
    val excludedTitles: Map<String, Set<String>> = emptyMap(),
    // 无键表示尚未配置；空集合表示明确不再选择；非空集合是暂停前的选择。
    val pausedGroupSelections: Map<AppGroup, Set<String>> = emptyMap()
) {
    fun allApps(): List<MonitoredAppDescriptor> =
        MonitoredAppCatalog.allApps + customApps.map { it.toDescriptor() }

    fun appsInGroup(group: AppGroup): List<MonitoredAppDescriptor> =
        allApps().filter { it.group == group }

    fun findAppByPackage(packageName: String): MonitoredAppDescriptor? {
        MonitoredAppCatalog.findByPackage(packageName, dynamicDefaultSmsPackage)?.let { return it }
        return customApps.firstOrNull { it.packageName == packageName }?.toDescriptor()
    }

    fun conversationsFor(app: FollowedChatApp): Set<FollowedConversation> =
        conversationsForApp(app.appId)

    fun conversationsForApp(appId: String): Set<FollowedConversation> {
        val chatApp = FollowedChatApp.entries.firstOrNull { it.appId == appId }
        val legacy = chatApp?.let { followedConversations[it] }.orEmpty()
        val perApp = appConversations[appId].orEmpty()
        return legacy + perApp
    }

    fun withAppConversations(
        appId: String,
        next: Set<FollowedConversation>
    ): NotificationWhitelistConfig {
        val chatApp = FollowedChatApp.entries.firstOrNull { it.appId == appId }
        val nextFollowed = if (chatApp != null) {
            followedConversations + (chatApp to next)
        } else {
            followedConversations
        }
        val exact = next.filter { it.match == ConversationMatch.EXACT }.map { it.name }.toSet()
        val removed = conversationsForApp(appId).filter { it.match == ConversationMatch.EXACT }.map { it.name }
        val exclusions = (excludedTitles[appId].orEmpty() + removed) - exact
        return copy(
            followedConversations = nextFollowed,
            appConversations = appConversations + (appId to next),
            excludedTitles = if (exclusions.isEmpty()) excludedTitles - appId
                else excludedTitles + (appId to exclusions)
        )
    }

    fun withAppEnabled(appId: String, enable: Boolean): NotificationWhitelistConfig =
        allApps().firstOrNull { it.id == appId }?.let { withSelection(it, enable) } ?: this

    fun withCustomAppAdded(app: CustomMonitoredApp, autoEnable: Boolean = true): NotificationWhitelistConfig {
        if (findAppByPackage(app.packageName) != null) return this
        val next = copy(customApps = customApps + app)
        return if (autoEnable) next.withSelection(app.toDescriptor(), true) else next
    }

    fun withCustomAppRemoved(packageName: String): NotificationWhitelistConfig {
        val app = customApps.firstOrNull { it.packageName == packageName } ?: return this
        val next = if (app.id in enabledAppIds) withSelection(app.toDescriptor(), false) else this
        val remaining = next.pausedGroupSelections[app.group].orEmpty() - app.id
        val paused = if (next.isGroupEnabled(app.group)) next.pausedGroupSelections - app.group
            else next.pausedGroupSelections + (app.group to remaining)
        return next.copy(
            customApps = customApps - app,
            appConversations = appConversations - app.id,
            pausedGroupSelections = paused,
            excludedTitles = excludedTitles - app.id
        )
    }

    private fun withSelection(app: MonitoredAppDescriptor, enable: Boolean): NotificationWhitelistConfig {
        val next = if (enable) enabledAppIds + app.id else enabledAppIds - app.id
        val hasSelection = appsInGroup(app.group).any { it.id in next }
        return copy(enabledAppIds = next, pausedGroupSelections = if (hasSelection) pausedGroupSelections - app.group
            else pausedGroupSelections + (app.group to emptySet()))
    }

    fun isGroupEnabled(group: AppGroup): Boolean =
        appsInGroup(group).any { it.id in enabledAppIds }

    fun withGroupToggled(group: AppGroup, enable: Boolean): NotificationWhitelistConfig {
        val groupApps = appsInGroup(group)
        val ids = groupApps.map { it.id }.toSet()
        val selected = enabledAppIds.intersect(ids)
        if (selected.isNotEmpty() == enable) return this
        if (!enable) return copy(enabledAppIds = enabledAppIds - ids,
            pausedGroupSelections = pausedGroupSelections + (group to selected))
        val restored = pausedGroupSelections[group]?.intersect(ids)
            ?: groupApps.filter { it.defaultEnabled }.map { it.id }.toSet().ifEmpty { ids.take(1).toSet() }
        return if (restored.isEmpty()) this
            else copy(enabledAppIds = enabledAppIds + restored, pausedGroupSelections = pausedGroupSelections - group)
    }

    fun allowsProposal(item: ParsedProposalItem): Boolean {
        if (item.sourceType != SourceType.NOTIFICATION) return true
        val pkg = item.notificationPackage ?: return false
        return allowsCapture(pkg, item.notificationConversationKey)
    }

    fun isPackageAllowed(packageName: String): Boolean {
        if (!masterListenEnabled) return false
        val desc = findAppByPackage(packageName) ?: return false
        return desc.id in enabledAppIds
    }

    /** Title rules are readable legacy data, not authorization for an Android envelope. */
    internal fun allowsCapture(packageName: String, conversationKey: String?): Boolean {
        if (!isPackageAllowed(packageName)) return false
        val appId = findAppByPackage(packageName)?.id ?: return false
        val scoped = FollowedChatApp.forPackage(packageName) != null ||
            appId in appConversations || conversationsForApp(appId).isNotEmpty()
        if (!scoped) return true
        return conversationKey != null && conversationsForApp(appId).any {
            it.conversationKey == conversationKey && it.match == ConversationMatch.EXACT
        }
    }

    internal fun isAppWide(packageName: String): Boolean = allowsCapture(packageName, null)

    // Used only for offline parsing and legacy-rule compatibility, never to open an Android body.
    internal fun allowsNotification(packageName: String, title: String?): Boolean =
        isPackageAllowed(packageName) && matchesConversation(packageName, title)

    private fun matchesConversation(packageName: String, title: String?): Boolean {
        val desc = findAppByPackage(packageName) ?: return false
        val conversations = conversationsForApp(desc.id)
        val isStrictChatApp = FollowedChatApp.forPackage(packageName) != null
        if (conversations.isEmpty()) {
            // 未设置过范围的普通应用允许整 App；移出最后一条规则不能反向扩大授权。
            return !isStrictChatApp && desc.id !in appConversations
        }
        val cleanTitle = cleanConversationTitle(title)
        if (cleanTitle.isEmpty() || cleanTitle in excludedTitles[desc.id].orEmpty()) return false
        return conversations.any { followed ->
            followed.name.isNotBlank() && when (followed.match) {
                ConversationMatch.EXACT -> cleanTitle == followed.name
                ConversationMatch.KEYWORD -> cleanTitle.contains(followed.name, ignoreCase = true)
            }
        }
    }
}
