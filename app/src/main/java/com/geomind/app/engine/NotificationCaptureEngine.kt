package com.geomind.app.engine

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

data class MonitoredAppDescriptor(
    val id: String,
    val displayName: String,
    val group: AppGroup,
    val packages: Set<String>,
    val defaultEnabled: Boolean
)

/**
 * 隐私优先的默认 App 监控目录（DESIGN.md v2.3）：
 * - 默认仅开启：短信快递、菜鸟、丰巢、学习通、雨课堂；
 * - 社交平台（QQ / TIM / 微信 / 钉钉）与购物/账单 App 默认全部关闭，由用户按需勾选。
 */
object MonitoredAppCatalog {

    val SMS_PACKAGES = setOf(
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.coloros.mms",
        "com.oplus.mms",
        "com.heytap.mms",
        "com.huawei.message",
        "com.ohos.mms",
        "com.hihonor.mms",
        "com.vivo.message",
        "com.vivo.mms",
        "com.iqoo.mms",
        "com.miui.mms"
    )

    val QQ_PACKAGES = setOf("com.tencent.mobileqq", "com.tencent.tim")
    val WECHAT_PACKAGES = setOf("com.tencent.mm")

    val allApps: List<MonitoredAppDescriptor> = listOf(
        MonitoredAppDescriptor("sms", "系统短信（取件码/账单）", AppGroup.SHOPPING_DELIVERY, SMS_PACKAGES, defaultEnabled = true),
        MonitoredAppDescriptor("cainiao", "菜鸟驿站", AppGroup.SHOPPING_DELIVERY, setOf("com.cainiao.wireless"), defaultEnabled = true),
        MonitoredAppDescriptor("fengchao", "丰巢快递柜", AppGroup.SHOPPING_DELIVERY, setOf("com.fcbox.hivebox"), defaultEnabled = true),
        MonitoredAppDescriptor("taobao", "淘宝", AppGroup.SHOPPING_DELIVERY, setOf("com.taobao.taobao"), defaultEnabled = false),
        MonitoredAppDescriptor("jd", "京东", AppGroup.SHOPPING_DELIVERY, setOf("com.jingdong.app.mall"), defaultEnabled = false),
        MonitoredAppDescriptor("pdd", "拼多多", AppGroup.SHOPPING_DELIVERY, setOf("com.xunmeng.pinduoduo"), defaultEnabled = false),

        MonitoredAppDescriptor("chaoxing", "学习通", AppGroup.CAMPUS_STUDY, setOf("com.chaoxing.mobile"), defaultEnabled = true),
        MonitoredAppDescriptor("yuketang", "雨课堂", AppGroup.CAMPUS_STUDY, setOf("com.xuetangx.ykt"), defaultEnabled = true),

        MonitoredAppDescriptor("qq", "QQ / TIM", AppGroup.SOCIAL_GROUP, QQ_PACKAGES, defaultEnabled = false),
        MonitoredAppDescriptor("wechat", "微信", AppGroup.SOCIAL_GROUP, WECHAT_PACKAGES, defaultEnabled = false),
        MonitoredAppDescriptor("dingtalk", "钉钉", AppGroup.SOCIAL_GROUP, setOf("com.alibaba.android.rimet"), defaultEnabled = false),

        MonitoredAppDescriptor("alipay", "支付宝", AppGroup.BILL_LIFE, setOf("com.eg.android.AlipayGphone"), defaultEnabled = false)
    )

    fun findByPackage(pkg: String, dynamicDefaultSmsPackage: String? = null): MonitoredAppDescriptor? {
        allApps.firstOrNull { pkg in it.packages }?.let { return it }
        if (!dynamicDefaultSmsPackage.isNullOrBlank() && pkg == dynamicDefaultSmsPackage) {
            return allApps.firstOrNull { it.id == "sms" }
        }
        return null
    }

    fun defaultEnabledAppIds(): Set<String> =
        allApps.filter { it.defaultEnabled }.map { it.id }.toSet()
}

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

    fun withCustomAppAdded(app: CustomMonitoredApp, autoEnable: Boolean = true): NotificationWhitelistConfig {
        if (findAppByPackage(app.packageName) != null) return this
        val nextEnabled = if (autoEnable) enabledAppIds + app.id else enabledAppIds
        return copy(
            customApps = customApps + app,
            enabledAppIds = nextEnabled
        )
    }

    fun withCustomAppRemoved(packageName: String): NotificationWhitelistConfig {
        val appId = CustomMonitoredApp.customAppId(packageName)
        return copy(
            customApps = customApps.filterNot { it.packageName == packageName },
            enabledAppIds = enabledAppIds - appId,
            appConversations = appConversations - appId,
            pausedGroupSelections = pausedGroupSelections.mapValues { it.value - appId },
            excludedTitles = excludedTitles - appId
        )
    }

    fun isGroupEnabled(group: AppGroup): Boolean {
        val groupIds = appsInGroup(group).map { it.id }
        return groupIds.any { it in enabledAppIds }
    }

    fun withGroupToggled(group: AppGroup, enable: Boolean): NotificationWhitelistConfig {
        val groupApps = appsInGroup(group)
        val groupIds = groupApps.map { it.id }.toSet()
        val selected = enabledAppIds.intersect(groupIds)
        if (selected.isNotEmpty() == enable) return this
        if (!enable) return copy(enabledAppIds = enabledAppIds - groupIds,
            pausedGroupSelections = pausedGroupSelections + (group to selected))
        val restored = pausedGroupSelections[group].orEmpty().intersect(groupIds)
            .ifEmpty { groupApps.filter { it.defaultEnabled }.map { it.id }.toSet() }
            .ifEmpty { groupIds.take(1).toSet() }
        return copy(enabledAppIds = enabledAppIds + restored, pausedGroupSelections = pausedGroupSelections - group)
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

/**
 * Android 通知四字段全量提取输入模型（纯 Kotlin，便于 JVM 单测）
 */
data class FourFieldNotificationInput(
    val packageName: String,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val textLines: List<String> = emptyList(),
    val messages: List<String> = emptyList(),
    val postTimeMillis: Long = System.currentTimeMillis(),
    val messageTimestampMillis: Long? = null,
    val visibleMessageCount: Int = 1,
    val isLatest: Boolean = true,
    val conversationKey: String? = null
)

private val qqMessageCount = Regex("""\d+\s*条新消息""")
private val sensitiveVerification = Regex("""验证码|动态密码|校验码|动态口令|登录密码|支付密码""")
private val bareCode = Regex("""^[\s\d零一二三四五六七八九]{4,12}$""")

// 仅在末条消息有明确截断痕迹、且展开字段逐字延续同一前缀时恢复正文。
private val clippedSuffix = Regex("""(?:\.{3,}|…+|点击查看详情|查看全文|展开查看|[\[【](?:长消息|消息过长)[\]】])\s*$""")

internal fun expandedContinuation(preview: String, expanded: String?): String? {
    val prefix = preview.trim().replace(clippedSuffix, "").trimEnd().trimEnd('.', '…').trimEnd()
    if (prefix.length < 6 || prefix == preview.trim()) return null
    return expanded?.trim()?.takeIf {
        it.length > prefix.length && it.startsWith(prefix) && '\n' !in it && '\r' !in it &&
            !clippedSuffix.containsMatchIn(it)
    }
}

internal fun FourFieldNotificationInput.splitMessages(messagesWithTimes: List<Pair<String, Long>>): List<FourFieldNotificationInput> {
    if (messagesWithTimes.isNotEmpty()) {
        // 一些聊天 App 更新通知预览时会暂时沿用旧的 MessagingStyle 消息列表。
        val chat = FollowedChatApp.forPackage(packageName)
        fun comparable(body: String): String {
            val unwrapped = removeRepeatedConversationPrefix(body.trim(), cleanConversationTitle(title))
            return if (chat == FollowedChatApp.QQ) CampusNotice.cleanEnvelope(unwrapped, qq = true) else unwrapped
        }
        val preview = (text?.takeIf(String::isNotBlank) ?: bigText)?.trim()
        val latest = messagesWithTimes.last().first
        val continuation = if (chat != null && (preview == null || preview == latest || preview == bigText)) {
            expandedContinuation(latest, bigText)
        } else null
        val candidate = preview?.let(::comparable).orEmpty()
        val known = messagesWithTimes.map { comparable(it.first) }.filter(String::isNotBlank)
        val appendPreview = continuation == null && chat != null && messagesWithTimes.all { it.second in 1 until postTimeMillis } &&
            preview != null && candidate.length >= 4 &&
            !preview.contains('\n') && !sensitiveVerification.containsMatchIn(preview) && !bareCode.matches(candidate) &&
            known.none { it.contains(candidate) || candidate.contains(it) }
        val count = messagesWithTimes.size + if (appendPreview) 1 else 0
        val structured = messagesWithTimes.mapIndexed { index, (body, timestamp) ->
            copy(
                messages = listOf(if (index == messagesWithTimes.lastIndex) continuation ?: body else body),
                messageTimestampMillis = timestamp.takeIf { it in 1..postTimeMillis },
                visibleMessageCount = count, isLatest = !appendPreview && index == messagesWithTimes.lastIndex
            )
        }
        if (!appendPreview) return structured
        return structured + copy(
            text = preview, bigText = null, textLines = emptyList(), messages = emptyList(),
            messageTimestampMillis = null, visibleMessageCount = count, isLatest = true
        )
    }
    val lines = textLines.map(String::trim).filter(String::isNotEmpty)
    if (packageName !in MonitoredAppCatalog.QQ_PACKAGES || lines.size < 2 ||
        !qqMessageCount.containsMatchIn(listOfNotNull(title, text, bigText).joinToString(" "))
    ) return listOf(this)
    // 折叠行没有逐条消息边界，验证码与相邻数字可能属于同一条消息。
    if (lines.any(sensitiveVerification::containsMatchIn)) {
        return listOf(copy(text = null, bigText = null))
    }
    val grouped = buildList<String> {
        for (line in lines) {
            if (isNotEmpty() && CampusNotice.isSupplement(line)) {
                set(lastIndex, last() + "\n" + line)
            } else {
                add(line)
            }
        }
    }
    return grouped.mapIndexed { index, line ->
        val latest = index == grouped.lastIndex
        val expandedLatest = bigText?.takeIf { latest && "\n" !in line && it.contains(line) && it.lineSequence().count() == 1 }
        copy(text = if (latest) text else null, bigText = expandedLatest, textLines = listOf(line),
            visibleMessageCount = grouped.size, isLatest = latest)
    }
}

internal fun FourFieldNotificationInput.trustedSendTime(): Long? =
    messageTimestampMillis?.takeIf { it in 1..postTimeMillis }

internal fun FourFieldNotificationInput.referenceTime(result: NotificationExtractionResult): Long? =
    trustedSendTime() ?: postTimeMillis.takeIf {
        isLatest && it > 0L && packageName in MonitoredAppCatalog.QQ_PACKAGES && result.extractedFieldUsed != "EXTRA_MESSAGES"
    }

enum class ExtractionOutcome {
    /** 拿到完整可用正文，可直接送入 L1/L2 脱敏解析 */
    COMPLETE_BODY,

    /** 仅显示“你有一条新消息”等空壳通知，直接丢弃 */
    EMPTY_SHELL,

    /** 通知被系统截断或含“查看详情/长消息”，不瞎编，生成待补全引导卡 */
    TRUNCATED_NEEDS_COMPLETION,

    /** 含登录/支付验证码，出于隐私安全直接隔离丢弃 */
    DROPPED_SENSITIVE_OTP
}

data class NotificationExtractionResult(
    val outcome: ExtractionOutcome,
    val sourceLabel: String,
    val appGroup: AppGroup,
    val extractedFieldUsed: String,
    val mergedText: String,
    val title: String,
    val hasHiddenMessages: Boolean = false,
    val cloudBody: String = "",
    val parsingText: String = mergedText,
    val possiblePreview: Boolean = false
)

/**
 * Android 通知四字段全量提取器与残缺态判定器（DESIGN.md v2.3）：
 * 优先级：EXTRA_MESSAGES -> EXTRA_BIG_TEXT -> EXTRA_TEXT_LINES -> EXTRA_TITLE + EXTRA_TEXT
 */
object NotificationFourFieldExtractor {

    private val EMPTY_SHELL_REGEX = Regex(
        """^(?:\[\d+条\]\s*)?(?:你?有?[一\d]+条新消息|收到[一\d]+条新消息|新消息提醒|\[图片\]|\[语音\]|\[视频\]|\[表情\]|\[动画表情\]|发来一条消息|请求添加你为好友)$"""
    )
    private val TRUNCATED_HINT_REGEX = Regex("""[\[【](?:长消息|消息过长)[\]】]|(?:点击查看详情|查看全文|展开查看)\s*$""")
    private val ELLIPSIS_END = Regex("""(?:\.{3,}|…+)\s*$""")
    private val UNFINISHED_QQ_FIELD = Regex(
        """(?:改到|调到|改至|改在|移至|安排在|调整为|请带上?|请携带|地点\s*[:：]|时间\s*[:：])\s*$"""
    )
    private val QQ_PREVIEW_CAP = 145..155
    private val QQ_TERMINAL_PUNCTUATION = Regex("[。！？.!?]$")
    private val QQ_PLACE_SIGNAL = Regex("地点|教室|大厅|校区|会议室|体育馆|实验楼|图书馆")
    private val UNFINISHED_QQ_TAIL = Regex("""[，,、；;：:]$|(?:并且|以及|包括|例如|如下|分别为|需要携带)$""")

    fun extract(
        input: FourFieldNotificationInput,
        config: NotificationWhitelistConfig,
        androidEnvelope: Boolean = false
    ): NotificationExtractionResult? {
        // 第 1 行硬守卫：未在白名单的 App 直接返回 null（零读取、零日志、零入库）
        if (androidEnvelope) {
            if (!config.allowsCapture(input.packageName, input.conversationKey)) return null
        } else if (!config.allowsNotification(input.packageName, input.title)) return null

        val desc = config.findAppByPackage(input.packageName) ?: return null
        val chatApp = FollowedChatApp.forPackage(input.packageName)
        val cleanTitle = if (chatApp == null) input.title?.trim().orEmpty() else cleanConversationTitle(input.title)
        val isQq = chatApp == FollowedChatApp.QQ
        val appName = when (input.packageName) {
            "com.tencent.mobileqq" -> "QQ"
            "com.tencent.tim" -> "TIM"
            else -> desc.displayName
        }

        // 严格按四字段优先级提取最完整正文
        val nonBlankMessages = input.messages.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanBigText = input.bigText?.trim().orEmpty()
        val nonBlankLines = input.textLines.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanText = input.text?.trim().orEmpty()

        val (fieldUsed, body) = when {
            nonBlankMessages.isNotEmpty() -> "EXTRA_MESSAGES" to nonBlankMessages.joinToString("\n")
            cleanBigText.isNotEmpty() -> "EXTRA_BIG_TEXT" to cleanBigText
            nonBlankLines.isNotEmpty() -> "EXTRA_TEXT_LINES" to nonBlankLines.joinToString("\n")
            else -> "EXTRA_TITLE_TEXT" to cleanText
        }

        val withTitle = buildString {
            if (cleanTitle.isNotEmpty() && !body.startsWith(cleanTitle)) {
                append(cleanTitle)
                if (body.isNotEmpty()) append("：")
            }
            append(body)
        }.trim()
        val displayBody = if (chatApp == null) withTitle else removeRepeatedConversationPrefix(body, cleanTitle)
        val parsingText = if (isQq) {
            displayBody.lineSequence().joinToString("\n") { CampusNotice.cleanEnvelope(it, qq = true) }.trim()
        } else displayBody
        val reportedCount = qqMessageCount.findAll(listOfNotNull(input.title, input.text, input.bigText, body).joinToString(" "))
            .mapNotNull { it.value.substringBefore('条').trim().toIntOrNull() }.maxOrNull() ?: 0
        val hidden = isQq && input.isLatest && reportedCount > input.visibleMessageCount

        val sourceLabel = buildSourceLabel(appName, cleanTitle)

        // 安全护栏：天然隔离登录/支付验证码
        if (sensitiveVerification.containsMatchIn(withTitle) || bareCode.matches(body)) {
            return NotificationExtractionResult(
                outcome = ExtractionOutcome.DROPPED_SENSITIVE_OTP,
                sourceLabel = sourceLabel,
                appGroup = desc.group,
                extractedFieldUsed = fieldUsed,
                mergedText = "",
                title = cleanTitle
            )
        }

        // 空壳通知检测（如“你有一条新消息”“[图片]”）
        val bodyOnly = if (chatApp != null) parsingText else body.ifEmpty { cleanTitle }
        if (parsingText.isBlank() || EMPTY_SHELL_REGEX.matches(bodyOnly) || EMPTY_SHELL_REGEX.matches(parsingText)) {
            return NotificationExtractionResult(
                outcome = ExtractionOutcome.EMPTY_SHELL,
                sourceLabel = sourceLabel,
                appGroup = desc.group,
                extractedFieldUsed = fieldUsed,
                mergedText = bodyOnly,
                title = cleanTitle,
                hasHiddenMessages = hidden
            )
        }

        val truncated = TRUNCATED_HINT_REGEX.containsMatchIn(bodyOnly) || when (chatApp) {
            FollowedChatApp.QQ -> fieldUsed != "EXTRA_BIG_TEXT" &&
                appearsCutOff(ELLIPSIS_END.replace(bodyOnly, "").trimEnd())
            FollowedChatApp.WECHAT, FollowedChatApp.DINGTALK -> false
            null -> ELLIPSIS_END.containsMatchIn(bodyOnly)
        }
        if (truncated) {
            return NotificationExtractionResult(
                outcome = ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION,
                sourceLabel = sourceLabel,
                appGroup = desc.group,
                extractedFieldUsed = fieldUsed,
                mergedText = displayBody,
                title = cleanTitle,
                hasHiddenMessages = hidden
            )
        }

        return NotificationExtractionResult(
            outcome = ExtractionOutcome.COMPLETE_BODY,
            sourceLabel = sourceLabel,
            appGroup = desc.group,
            extractedFieldUsed = fieldUsed,
            mergedText = displayBody,
            title = cleanTitle,
            hasHiddenMessages = hidden,
            cloudBody = if (chatApp == null) body else parsingText,
            parsingText = parsingText,
            possiblePreview = chatApp == FollowedChatApp.QQ && fieldUsed != "EXTRA_BIG_TEXT" &&
                bodyOnly.length in QQ_PREVIEW_CAP && !hasQqTimeSignal(bodyOnly) &&
                !QQ_TERMINAL_PUNCTUATION.containsMatchIn(bodyOnly)
        )
    }

    private fun appearsCutOff(body: String): Boolean {
        if (UNFINISHED_QQ_FIELD.containsMatchIn(body)) return true
        // 长度只用于筛选预览，QQ 折叠条数或一条很长的完整消息本身都不能证明截断。
        if (body.length < 60) return false
        // Captured QQ preview ended at this phrase, without an ellipsis, at the preview cap.
        if (body.length in QQ_PREVIEW_CAP && body.endsWith("确保个人信息准确无误") &&
            !hasQqTimeSignal(body) && !QQ_PLACE_SIGNAL.containsMatchIn(body)) return true
        return UNFINISHED_QQ_TAIL.containsMatchIn(body) ||
            listOf('（' to '）', '(' to ')', '【' to '】', '《' to '》').any { (open, close) ->
                body.count { it == open } > body.count { it == close }
            }
    }

    private fun hasQqTimeSignal(body: String): Boolean =
        MessageTime.hasClock(body) || MessageTime.hasDateHint(body)

    private fun buildSourceLabel(appName: String, title: String): String {
        val shortApp = appName.substringBefore("（").trim()
        return if (title.isNotBlank() && !title.equals(shortApp, ignoreCase = true)) {
            "$shortApp · ${title.take(16)}"
        } else {
            shortApp
        }
    }
}

/**
 * 根据来源与应用名称归类到 Tab 1 的 5 大 App 种类分组
 */
object TaskAppGroupClassifier {

    fun classify(task: TaskEntity): AppGroup {
        if (task.sourceType == SourceType.MANUAL) return AppGroup.MANUAL
        val src = (task.sourceApp ?: "").lowercase()
        return when {
            src.contains("菜鸟") || src.contains("丰巢") || src.contains("淘宝") ||
                src.contains("京东") || src.contains("拼多多") || src.contains("快递") ||
                task.category == TaskCategory.DELIVERY -> AppGroup.SHOPPING_DELIVERY

            src.contains("qq") || src.contains("tim") || src.contains("微信") ||
                src.contains("钉钉") || src.contains("群") -> AppGroup.SOCIAL_GROUP

            src.contains("学习通") || src.contains("雨课堂") || src.contains("教务") ||
                src.contains("图书馆") || task.category == TaskCategory.STUDY ||
                task.category == TaskCategory.CLASS_VENUE -> AppGroup.CAMPUS_STUDY

            src.contains("支付宝") || src.contains("账单") || src.contains("续费") ||
                task.category == TaskCategory.BILL -> AppGroup.BILL_LIFE

            else -> AppGroup.BILL_LIFE
        }
    }
}
