package com.geomind.app.engine

enum class FollowedChatApp(val appId: String, val label: String, val packages: Set<String>) {
    QQ("qq", "QQ / TIM", MonitoredAppCatalog.QQ_PACKAGES),
    WECHAT("wechat", "微信", MonitoredAppCatalog.WECHAT_PACKAGES),
    DINGTALK("dingtalk", "钉钉", setOf("com.alibaba.android.rimet"));

    companion object {
        fun forPackage(packageName: String): FollowedChatApp? =
            entries.firstOrNull { packageName in it.packages }
    }
}

enum class ConversationMatch { EXACT, KEYWORD }

data class FollowedConversation(
    val name: String, val match: ConversationMatch, val conversationKey: String? = null
)

data class CustomMonitoredApp(
    val packageName: String,
    val displayName: String,
    val group: AppGroup
) {
    val id: String get() = customAppId(packageName)

    fun toDescriptor(): MonitoredAppDescriptor = MonitoredAppDescriptor(
        id = id,
        displayName = displayName,
        group = group,
        packages = setOf(packageName),
        defaultEnabled = false
    )

    companion object {
        fun customAppId(packageName: String): String = "custom:$packageName"
    }
}

private val messageCountSuffix = Regex(
    """\s*(?:\(\s*\d+\s*条(?:新消息)?\s*\)|（\s*\d+\s*条(?:新消息)?\s*）|\[\s*\d+\s*条(?:新消息)?\s*]|［\s*\d+\s*条(?:新消息)?\s*］)$"""
)
private val leadingCountPrefix = Regex(
    """^\s*(?:\[\s*\d+\s*条(?:新消息)?\s*]|［\s*\d+\s*条(?:新消息)?\s*］|\(\s*\d+\s*条(?:新消息)?\s*\)|（\s*\d+\s*条(?:新消息)?\s*）)\s*"""
)
private val genericTitle = Regex(
    """(?:腾讯)?QQ|手机QQ|TIM|微信|WeChat|钉钉|企业微信|飞书|新消息(?:提醒)?|(?:[你您]\s*)?(?:有|收到)了?\s*(?:[一二两三四五六七八九十百\d]+\s*条)?新消息|\d+\s*条新消息|\[(?:图片|语音|视频|表情|动画表情|文件)]""",
    RegexOption.IGNORE_CASE
)
private val bodySeparator = Regex("""\s*[:：|｜—]\s*|\s+-\s+""")
private val countPrefix = Regex("""^\s*\[\s*\d+\s*条(?:新消息)?\s*]\s*""")

/**
 * 通用对话框标题清洗：
 * 1. 剥离尾部/头部计数尾巴（如 (3条新消息)、（3条新消息）、[2条]、［2条］）；
 * 2. 过滤“你收到了一条新消息”“你有一条新消息”“QQ”“微信”等空壳/泛化标题，避免污染待选列表。
 */
internal fun cleanConversationTitle(raw: String?): String {
    var title = raw.orEmpty().trim()
    while (true) {
        val withoutSuffix = messageCountSuffix.replace(title, "").trimEnd()
        val withoutPrefix = leadingCountPrefix.replace(withoutSuffix, "").trimStart()
        if (title == withoutPrefix) return title.takeUnless(genericTitle::matches).orEmpty()
        title = withoutPrefix
    }
}

internal fun removeRepeatedConversationPrefix(body: String, title: String): String {
    if (title.isBlank()) return body
    val firstLine = body.lineSequence().first()
    val start = countPrefix.find(firstLine)?.range?.last?.plus(1) ?: 0
    val separator = bodySeparator.findAll(firstLine, start).firstOrNull {
        cleanConversationTitle(firstLine.substring(start, it.range.first)) == title
    } ?: return body
    return body.substring(separator.range.last + 1).trimStart()
}

internal fun availableConversationTitles(
    rawTitles: List<String>,
    followed: Set<FollowedConversation>
): List<String> = rawTitles.map(::cleanConversationTitle)
    .filter(String::isNotEmpty)
    .distinct()
    .filter { title -> followed.none { it.name == title } }

internal fun migrateEnabledNotificationApps(appIds: Set<String>, groupNames: Set<String>?): Set<String> =
    if (groupNames == null) appIds.toSet()
    else MonitoredAppCatalog.allApps.filter { it.id in appIds && it.group.name in groupNames }.map { it.id }.toSet()
