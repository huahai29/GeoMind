package com.geomind.app

import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.availableConversationTitles
import com.geomind.app.engine.cleanConversationTitle
import com.geomind.app.engine.migrateEnabledNotificationApps
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.ExtractionOutcome
import com.geomind.app.engine.FourFieldNotificationInput
import com.geomind.app.engine.NotificationFourFieldExtractor
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.referenceTime
import com.geomind.app.engine.trustedSendTime
import com.geomind.app.engine.splitMessages
import java.time.LocalDateTime
import java.time.ZoneId
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.TaskAppGroupClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3B 通知监听白名单零捕获、QQ 群名关键词过滤、四字段全量提取、残缺兜底与 App 分组单测
 */
class NotificationCaptureEngineTest {
    @Test fun chatKeywordsCanBeConfiguredWhilePausedAndOnlyMatchTitles() {
        for (app in listOf(FollowedChatApp.QQ, FollowedChatApp.WECHAT)) {
            val pkg = app.packages.first()
            val paused = NotificationWhitelistConfig(masterListenEnabled = false, enabledAppIds = setOf(app.appId))
                .withAppConversations(app.appId, setOf(FollowedConversation("班级", ConversationMatch.KEYWORD)))
            assertFalse(paused.allowsNotification(pkg, "班级通知群"))
            val active = paused.copy(masterListenEnabled = true)
            assertTrue(active.allowsNotification(pkg, "班级通知群"))
            assertFalse(active.allowsNotification(pkg, "私人会话"))
        }
    }

    @Test fun expandedChatRestoresOnlyMatchingLatestMessageAndRetainsOtpGuard() {
        val clipped = "明天请各位同学到图书馆集合，时间：…"
        val full = clipped.dropLast(1) + "下午三点"
        val input = FourFieldNotificationInput("com.tencent.mobileqq", "班级通知群", clipped, full, postTimeMillis = 3000)
        val split = input.splitMessages(listOf(clipped to 1000L, clipped to 2000L))
        assertEquals(listOf(clipped), split.first().messages)
        assertEquals(listOf(full), split.last().messages)
        assertEquals(2000L, split.last().messageTimestampMillis)
        fun extract(big: String) = NotificationFourFieldExtractor.extract(
            input.copy(bigText = big).splitMessages(listOf(clipped to 2000L)).single(), followedClassGroup
        )!!.outcome
        assertEquals(ExtractionOutcome.COMPLETE_BODY, extract(full))
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, extract("无关的消息"))
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, extract(full + "\n另一条消息"))
        assertEquals(ExtractionOutcome.DROPPED_SENSITIVE_OTP, extract(full + " 验证码 123456"))
    }


    @Test
    fun newerChatPreviewIsNotLostWhenMessagingStyleStillContainsOnlyHistory() {
        val history = "明天10点在图书馆开班会"
        val latest = "明天下午3点在体育馆体测"
        val input = FourFieldNotificationInput(
            "com.tencent.mobileqq", "测试群 (2条新消息)", "同学：$latest", null, postTimeMillis = 2000
        )
        val split = input.splitMessages(listOf(history to 1000L))
        assertEquals(2, split.size)
        assertEquals(listOf(history), split.first().messages)
        assertFalse(split.first().isLatest)
        assertTrue(split.last().isLatest)
        assertEquals("同学：$latest", split.last().text)
        assertEquals(null, split.last().trustedSendTime())
        assertEquals(1, input.copy(text = "同学：$history").splitMessages(listOf(history to 1000L)).size)
        assertEquals(1, input.copy(text = "验证码 123456").splitMessages(listOf(history to 1000L)).size)
    }

    private val followedClassGroup = NotificationWhitelistConfig(
        enabledAppIds = NotificationWhitelistConfig().enabledAppIds + "qq",
        followedConversations = mapOf(
            FollowedChatApp.QQ to setOf(FollowedConversation("班级通知群", ConversationMatch.EXACT))
        )
    )

    @Test
    fun qqLongPreviewWithoutEllipsisRequiresCompletionBeforeParsing() {
        val config = followedClassGroup
        val completeClause = "班长：明天下午三点在图书馆开班会，请各组负责人提前核对纸质名单和考勤材料并通知本组同学"
        val partial = "$completeClause。班会流程以班级最新通知为准，结束后需要提交签字表，补交材料包括"
        val input = FourFieldNotificationInput("com.tencent.mobileqq", "班级通知群", partial, null)
        for (preview in listOf(input, input.copy(text = null, messages = listOf(partial)))) {
            val result = NotificationFourFieldExtractor.extract(preview, config)!!
            assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, result.outcome)
            assertTrue(result.mergedText.endsWith("包括"))
        }

        val explicitCut = input.copy(text = "班长：原定明天的大物实验改到")
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION,
            NotificationFourFieldExtractor.extract(explicitCut, config)?.outcome)

        val expanded = input.copy(bigText = "${partial}签字表和电子名单")
        assertEquals(ExtractionOutcome.COMPLETE_BODY,
            NotificationFourFieldExtractor.extract(expanded, config)?.outcome)

        val sms = input.copy(packageName = "com.android.mms")
        assertEquals(ExtractionOutcome.COMPLETE_BODY, NotificationFourFieldExtractor.extract(sms, config)?.outcome)
    }

    @Test
    fun qqTextFallbackUsesPostTimeAndRemovesSenderAndGroupEnvelope() {
        val zone = ZoneId.systemDefault()
        val post = LocalDateTime.of(2026, 12, 12, 18, 5).atZone(zone).toInstant().toEpochMilli()
        val config = followedClassGroup
        val body = "示例同学(3条新消息)：@全体成员 明天上午10点半在图书馆参加志愿服务培训会"
        val input = FourFieldNotificationInput("com.tencent.mobileqq", "班级通知群", body, null, postTimeMillis = post)
        for (source in listOf(input, input.copy(text = "展开预览", bigText = body))) {
            val extracted = NotificationFourFieldExtractor.extract(source, config)!!
            assertEquals(ExtractionOutcome.COMPLETE_BODY, extracted.outcome)
            assertTrue(extracted.hasHiddenMessages)
            assertTrue(extracted.mergedText.contains("示例同学"))
            assertFalse(extracted.parsingText.contains("示例同学"))
            assertFalse(extracted.mergedText.contains("班级通知群"))
            val result = LocalTaskParser().parse(extracted.parsingText, extracted.sourceLabel,
                source.trustedSendTime(), emptyList(), emptyList(), source.referenceTime(extracted)).single()
            assertEquals("志愿服务培训会", result.patch.title)
            assertEquals(LocalDateTime.of(2026, 12, 13, 10, 30).atZone(zone).toInstant().toEpochMilli(), result.patch.deadlineMillis)
            assertEquals(null, result.sourceTimestampMillis)
            assertEquals(post, result.referenceTimestampMillis)
        }
    }

    @Test
    fun collapsedQqLinesRetainVisibleMessagesAndDoNotDateHistoricalLinesByPostTime() {
        val config = followedClassGroup
        val input = FourFieldNotificationInput("com.tencent.mobileqq", "班级通知群 (3条新消息)",
            "学委：明天上午10点半开培训会", null,
            textLines = listOf("班长：明天上午9点开年级大会", "学委：明天上午10点半开培训会"), postTimeMillis = 100_000)
        val messages = input.splitMessages(emptyList())
        val extracted = messages.map { NotificationFourFieldExtractor.extract(it, config)!! }
        assertEquals(2, messages.size)
        assertEquals(listOf(null, 100_000L), messages.zip(extracted).map { (item, result) -> item.referenceTime(result) })
        assertTrue(messages.all { it.trustedSendTime() == null })
        assertEquals(listOf(false, true), extracted.map { it.hasHiddenMessages })
        assertTrue(extracted.first().parsingText.startsWith("明天上午9点"))

        val style = input.splitMessages(listOf("历史消息" to 45_000L, "无有效时间" to 102_000L))
        assertEquals(listOf(45_000L, null), style.map { it.trustedSendTime() })
        assertEquals(listOf(45_000L, null), style.map { it.referenceTime(NotificationFourFieldExtractor.extract(it, config)!!) })
    }

    @Test
    fun foldedContinuationBelongsToItsPrecedingMessageAndAmbiguousCodesStayLocal() {
        val config = followedClassGroup
        val input = FourFieldNotificationInput(
            "com.tencent.mobileqq", "班级通知群 (3条新消息)", "学委：上午9点开班会", null,
            textLines = listOf("班长：明天下午3点开年级大会", "地点：图书馆", "学委：上午9点开班会")
        )
        val visible = input.splitMessages(emptyList()).map { NotificationFourFieldExtractor.extract(it, config)!! }
        assertEquals(2, visible.size)
        assertTrue(visible.first().mergedText.endsWith("地点：图书馆"))
        assertFalse(visible.last().mergedText.contains("图书馆"))

        val mixed = input.copy(textLines = listOf("登录验证码", "123456", input.text!!))
        val folded = NotificationFourFieldExtractor.extract(mixed.splitMessages(emptyList()).single(), config)!!
        assertEquals(ExtractionOutcome.DROPPED_SENSITIVE_OTP, folded.outcome)
        assertEquals("", folded.cloudBody)

        val grouped = mixed.splitMessages(listOf("验证码 123456" to 1L, "上午9点开班会" to 2L))
            .map { NotificationFourFieldExtractor.extract(it, config)!! }
        assertEquals(listOf(ExtractionOutcome.DROPPED_SENSITIVE_OTP, ExtractionOutcome.COMPLETE_BODY), grouped.map { it.outcome })
        assertFalse(grouped.last().cloudBody.contains("123456"))
    }

    @Test
    fun testUncheckedAppsHaveZeroCaptureByDefault() {
        val defaultConfig = NotificationWhitelistConfig()

        // 社交 App（QQ / 微信）与未勾选 App 默认 100% 零捕获
        assertFalse(defaultConfig.isPackageAllowed("com.tencent.mm"))
        assertFalse(defaultConfig.isPackageAllowed("com.tencent.mobileqq"))
        assertFalse(defaultConfig.isPackageAllowed("com.taobao.taobao"))
        assertFalse(defaultConfig.isPackageAllowed("com.unknown.random.app"))

        val wechatResult = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.mm",
                title = "好友",
                text = "明天下午3点开会",
                bigText = null
            ),
            defaultConfig
        )
        assertNull(wechatResult)

        // 短信快递与学习通默认放行（含 vivo 与动态默认短信包名适配）
        assertTrue(defaultConfig.isPackageAllowed("com.android.mms"))
        assertTrue(defaultConfig.isPackageAllowed("com.vivo.mms"))
        assertTrue(defaultConfig.isPackageAllowed("com.chaoxing.mobile"))

        val dynamicOemConfig = NotificationWhitelistConfig(dynamicDefaultSmsPackage = "com.custom.oem.sms")
        assertTrue(dynamicOemConfig.isPackageAllowed("com.custom.oem.sms"))
        val oemSmsResult = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.custom.oem.sms",
                title = "13800138000",
                text = "【菜鸟驿站】您的包裹已到达东区菜鸟驿站，凭取件码 3-2-104 领取",
                bigText = null
            ),
            dynamicOemConfig
        )
        assertEquals(ExtractionOutcome.COMPLETE_BODY, oemSmsResult?.outcome)
    }

    @Test
    fun testQqGroupKeywordFilterBlocksPrivateChatAndAllowsCourseGroup() {
        val config = NotificationWhitelistConfig(
            enabledAppIds = NotificationWhitelistConfig().enabledAppIds + "qq",
            followedConversations = mapOf(
                FollowedChatApp.QQ to setOf(FollowedConversation("通知", ConversationMatch.KEYWORD))
            )
        )

        val privateChat = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.mobileqq",
                title = "室友张三",
                text = "今晚去吃火锅吗",
                bigText = null
            ),
            config
        )
        assertNull(privateChat)

        val courseGroup = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.mobileqq",
                title = "软件2301通知群",
                text = "班长：明天大物实验改到实验楼B301",
                bigText = null
            ),
            config
        )
        assertEquals(ExtractionOutcome.COMPLETE_BODY, courseGroup?.outcome)
        assertTrue(courseGroup?.mergedText?.contains("实验楼B301") == true)
    }

    @Test
    fun testFourFieldPriorityExtractionAndOtpEmptyTruncatedHandling() {
        val config = NotificationWhitelistConfig(
            enabledAppIds = NotificationWhitelistConfig().enabledAppIds + "qq",
            followedConversations = mapOf(
                FollowedChatApp.QQ to setOf(FollowedConversation("通知", ConversationMatch.KEYWORD))
            )
        )

        // 1. EXTRA_MESSAGES 优先级最高
        val msgResult = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.mobileqq",
                title = "物理课程通知群",
                text = "短预览",
                bigText = "展开大文本",
                textLines = listOf("折叠行1"),
                messages = listOf("老师：明天大物实验改到实验楼B301", "老师：预习报告照常带")
            ),
            config
        )
        assertNotNull(msgResult)
        assertEquals("EXTRA_MESSAGES", msgResult!!.extractedFieldUsed)
        assertEquals(ExtractionOutcome.COMPLETE_BODY, msgResult.outcome)
        assertTrue(msgResult.mergedText.contains("预习报告照常带"))

        // 2. EXTRA_BIG_TEXT 次之
        val bigTextResult = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.android.mms",
                title = "菜鸟驿站",
                text = "您的包裹已到...",
                bigText = "【菜鸟驿站】您的包裹已到东区菜鸟驿站，凭取件码 3-2-104 领取"
            ),
            config
        )
        assertEquals("EXTRA_BIG_TEXT", bigTextResult?.extractedFieldUsed)
        assertEquals(ExtractionOutcome.COMPLETE_BODY, bigTextResult?.outcome)

        // 3. 登录/支付验证码天然隔离
        val otpResult = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.android.mms",
                title = "某银行",
                text = "您的短信验证码为 654321，5分钟内有效",
                bigText = null
            ),
            config
        )
        assertEquals(ExtractionOutcome.DROPPED_SENSITIVE_OTP, otpResult?.outcome)

        // 4. 空壳通知直接丢弃
        val emptyShell = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.mobileqq",
                title = "课程通知群",
                text = "你有一条新消息",
                bigText = null
            ),
            config
        )
        assertEquals(ExtractionOutcome.EMPTY_SHELL, emptyShell?.outcome)

        // 5. 被截断的残缺通知 -> 生成待补全引导卡，绝不瞎编
        val truncated = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.chaoxing.mobile",
                title = "学习通",
                text = "软件工程老师发布新作业：请同学们在下周...",
                bigText = null
            ),
            config
        )
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, truncated?.outcome)
    }

    @Test
    fun conversationRulesAreAppScopedAndUseOnlyTheNormalizedTitle() {
        val group = FollowedConversation("软件班通知群", ConversationMatch.EXACT)
        val keyword = FollowedConversation("课代表", ConversationMatch.KEYWORD)
        val config = NotificationWhitelistConfig(
            enabledAppIds = setOf("qq", "wechat"),
            followedConversations = mapOf(
                FollowedChatApp.QQ to setOf(group),
                FollowedChatApp.WECHAT to setOf(keyword)
            )
        )
        val qq = "com.tencent.mobileqq"
        val tim = "com.tencent.tim"
        val wechat = "com.tencent.mm"
        assertTrue(config.allowsNotification(qq, "软件班通知群(3条新消息)"))
        assertTrue(config.allowsNotification(tim, " 软件班通知群（3条新消息）[2条] "))
        assertFalse(config.allowsNotification(qq, "软件班通知群二群"))
        assertFalse(config.allowsNotification(qq, "QQ(3条新消息)"))
        assertFalse(config.allowsNotification(qq, null))
        assertFalse(config.allowsNotification(wechat, "软件班通知群"))
        assertTrue(config.allowsNotification(wechat, "物理课代表[2条]"))
        assertFalse(config.copy(masterListenEnabled = false).allowsNotification(qq, group.name))
        assertFalse(config.copy(enabledAppIds = setOf("wechat")).allowsNotification(qq, group.name))
        assertFalse(config.copy(followedConversations = emptyMap()).allowsNotification(wechat, keyword.name))
        assertNull(NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(wechat, "陌生人", "物理课代表：快来上课", null), config
        ))
    }

    @Test
    fun candidatesDeduplicateCountedTitlesAndExcludeFollowedNames() {
        val names = listOf("软件班通知群(3条新消息)", "软件班通知群[2条]", "学习委员", "QQ（3条新消息）", "[2条]")
        assertEquals(listOf("软件班通知群", "学习委员"), availableConversationTitles(names, emptySet()))
        assertEquals(
            listOf("学习委员"),
            availableConversationTitles(names, setOf(FollowedConversation("软件班通知群", ConversationMatch.EXACT)))
        )
    }

    @Test
    fun legacyGroupPausesRemainEffectiveDuringMigration() {
        val appIds = setOf("sms", "qq", "wechat", "alipay")
        assertEquals(appIds, migrateEnabledNotificationApps(appIds, null))
        assertEquals(setOf("sms", "alipay"), migrateEnabledNotificationApps(appIds, setOf("SHOPPING_DELIVERY", "BILL_LIFE")))
        assertTrue(NotificationWhitelistConfig().enabledAppIds.intersect(setOf("qq", "wechat", "dingtalk", "alipay")).isEmpty())
    }

    @Test
    fun qqPreviewKeepsVisibleTextAndRequiresEvidenceBeyondAnEllipsis() {
        val group = "软件班通知群"
        val config = NotificationWhitelistConfig(
            enabledAppIds = setOf("qq", "wechat"),
            followedConversations = FollowedChatApp.entries.associateWith {
                setOf(FollowedConversation(group, ConversationMatch.EXACT))
            }
        )
        val input = FourFieldNotificationInput("com.tencent.mobileqq", "$group(3条新消息)", null, null)
        fun extract(text: String) = NotificationFourFieldExtractor.extract(input.copy(text = text), config)!!
        val complete = extract("$group：原计划发到$group…")
        assertEquals(ExtractionOutcome.COMPLETE_BODY, complete.outcome)
        assertEquals("原计划发到$group…", complete.mergedText)
        assertTrue(complete.hasHiddenMessages)
        assertEquals("另一个群：下周再说...", extract("另一个群：下周再说...").mergedText)
        assertEquals("$group 明天见", extract("$group 明天见").mergedText)
        assertEquals(ExtractionOutcome.TRUNCATED_NEEDS_COMPLETION, extract("$group：地点：…").outcome)
        assertEquals("请同学们确认【消息过长】", extract("$group：请同学们确认【消息过长】").mergedText)
        assertEquals(ExtractionOutcome.COMPLETE_BODY, NotificationFourFieldExtractor.extract(
            input.copy(text = "地点：…", bigText = "$group：地点：A301…"), config
        )?.outcome)
        assertEquals("请到教室集合", NotificationFourFieldExtractor.extract(
            input.copy(packageName = "com.tencent.mm", text = "$group：请到教室集合"), config
        )?.mergedText)
    }

    @Test
    fun testTaskAppGroupFiveWayClassification() {
        val delivery = TaskEntity(title = "取快递", sourceType = SourceType.NOTIFICATION, sourceApp = "短信 · 菜鸟驿站", category = TaskCategory.DELIVERY)
        val qqGroup = TaskEntity(title = "调课", sourceType = SourceType.NOTIFICATION, sourceApp = "QQ · 软件2301通知群", category = TaskCategory.CLASS_VENUE)
        val study = TaskEntity(title = "交作业", sourceType = SourceType.NOTIFICATION, sourceApp = "学习通", category = TaskCategory.STUDY)
        val bill = TaskEntity(title = "会员续费", sourceType = SourceType.NOTIFICATION, sourceApp = "支付宝账单", category = TaskCategory.BILL)
        val manual = TaskEntity(title = "打印报告", sourceType = SourceType.MANUAL, category = TaskCategory.STUDY)

        assertEquals(AppGroup.SHOPPING_DELIVERY, TaskAppGroupClassifier.classify(delivery))
        assertEquals(AppGroup.SOCIAL_GROUP, TaskAppGroupClassifier.classify(qqGroup))
        assertEquals(AppGroup.CAMPUS_STUDY, TaskAppGroupClassifier.classify(study))
        assertEquals(AppGroup.BILL_LIFE, TaskAppGroupClassifier.classify(bill))
        assertEquals(AppGroup.MANUAL, TaskAppGroupClassifier.classify(manual))
    }

    @Test
    fun groupMasterSwitchStaysStrictlySyncedWithChildApps() {
        val defaultConfig = NotificationWhitelistConfig()
        // 默认社交组全部未勾选 -> 分组总开关必须为关
        assertFalse(defaultConfig.isGroupEnabled(AppGroup.SOCIAL_GROUP))
        // 默认校园与学习组开启了学习通 -> 分组总开关为开
        assertTrue(defaultConfig.isGroupEnabled(AppGroup.CAMPUS_STUDY))

        // 手动关闭校园组所有子 App -> 分组总开关自动为关
        val campusIds = defaultConfig.appsInGroup(AppGroup.CAMPUS_STUDY).map { it.id }.toSet()
        val allCampusOff = defaultConfig.copy(enabledAppIds = defaultConfig.enabledAppIds - campusIds)
        assertFalse(allCampusOff.isGroupEnabled(AppGroup.CAMPUS_STUDY))

        // 拨开分组总开关 -> 至少开启一个首选子 App
        val socialOn = defaultConfig.withGroupToggled(AppGroup.SOCIAL_GROUP, true)
        assertTrue(socialOn.isGroupEnabled(AppGroup.SOCIAL_GROUP))
        assertTrue(socialOn.enabledAppIds.any { id -> socialOn.appsInGroup(AppGroup.SOCIAL_GROUP).any { it.id == id } })

        // 拨关分组总开关 -> 关闭该组所有子 App（含自定义 App）
        val withCustom = socialOn.withCustomAppAdded(
            CustomMonitoredApp("com.tencent.wework", "企业微信", AppGroup.SOCIAL_GROUP)
        )
        assertTrue(withCustom.isGroupEnabled(AppGroup.SOCIAL_GROUP))
        val socialOff = withCustom.withGroupToggled(AppGroup.SOCIAL_GROUP, false)
        assertFalse(socialOff.isGroupEnabled(AppGroup.SOCIAL_GROUP))
        assertFalse(socialOff.isPackageAllowed("com.tencent.wework"))
    }

    @Test
    fun customInstalledAppSupportsUniversalExtractionAndPerAppDialogFilter() {
        val wework = CustomMonitoredApp("com.tencent.wework", "企业微信", AppGroup.SOCIAL_GROUP)
        val added = NotificationWhitelistConfig().withCustomAppAdded(wework)
        assertTrue(added.isPackageAllowed("com.tencent.wework"))
        assertEquals(wework.id, added.findAppByPackage("com.tencent.wework")?.id)

        // 未配置特定对话框时，新加入的非 QQ/微信 App 允许通用四字段提取
        val allAllowed = NotificationFourFieldExtractor.extract(
            FourFieldNotificationInput(
                packageName = "com.tencent.wework",
                title = "软件工程项目组(2条新消息)",
                text = "明天下午3点在主楼302开评审会",
                bigText = null
            ),
            added
        )
        assertEquals(ExtractionOutcome.COMPLETE_BODY, allAllowed?.outcome)
        assertTrue(allAllowed?.sourceLabel?.contains("企业微信") == true)

        // 配置该 App 专属监听对话框后，严格按对话框白名单过滤
        val scoped = added.withAppConversations(
            wework.id,
            setOf(FollowedConversation("软件工程项目组", ConversationMatch.EXACT))
        )
        assertTrue(scoped.allowsNotification("com.tencent.wework", "软件工程项目组(3条新消息)"))
        assertFalse(scoped.allowsNotification("com.tencent.wework", "闲聊水群"))
        assertNull(
            NotificationFourFieldExtractor.extract(
                FourFieldNotificationInput("com.tencent.wework", "闲聊水群", "今晚去聚餐", null),
                scoped
            )
        )

        // 移出自定义 App 后清理配置并彻底零捕获
        val removed = scoped.withCustomAppRemoved(wework.packageName)
        assertFalse(removed.isPackageAllowed("com.tencent.wework"))
        assertTrue(removed.conversationsForApp(wework.id).isEmpty())
    }

    @Test
    fun universalTitleCleaningStripsCountsAndFiltersEmptyShells() {
        assertEquals("24河北计算机李论", cleanConversationTitle("24河北计算机李论(3条新消息)"))
        assertEquals("宿舍群", cleanConversationTitle("[2条] 宿舍群"))
        assertEquals("软件班通知群", cleanConversationTitle("软件班通知群（5条新消息）[2条]"))
        assertEquals("", cleanConversationTitle("你收到了一条新消息"))
        assertEquals("", cleanConversationTitle("你收到1条新消息"))
        assertEquals("", cleanConversationTitle("QQ(3条新消息)"))
        assertEquals("", cleanConversationTitle("微信[2条]"))
        assertEquals("", cleanConversationTitle("企业微信"))
    }
}
