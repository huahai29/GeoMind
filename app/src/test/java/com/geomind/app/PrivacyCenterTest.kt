package com.geomind.app

import com.geomind.app.data.ReminderTrace
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.*
import com.geomind.app.service.canResumeRelay
import com.geomind.app.ui.*
import org.junit.Assert.*
import org.junit.Test

class PrivacyCenterTest {
    @Test fun collapseOnlyWhenAllGrantedAndServiceConnected() {
        val all = List(4) { true }
        assertTrue(permissionsReady(all, true))
        assertFalse(permissionsReady(all, false))
        for (i in all.indices) assertFalse(permissionsReady(all.toMutableList().apply { set(i,false) },true))
    }

    @Test fun poiDoesNotOverwriteUserEdits() {
        assertEquals("学武楼", suggestPlaceName("",true,"学武楼"))
        assertEquals("学武楼", suggestPlaceName("旧地点",false," 学武楼 "))
        assertEquals("自习室", suggestPlaceName("自习室",true,"学武楼"))
        assertEquals("旧地点", suggestPlaceName("旧地点",false,null))
    }

    @Test fun removingLastRuleDoesNotOpenEntireAppAndUndoCannotOverrideLaterChanges() {
        val rule = FollowedConversation("选课通知", ConversationMatch.EXACT)
        val initial = NotificationWhitelistConfig(enabledAppIds = setOf("chaoxing"))
        val pkg = "com.chaoxing.mobile"
        assertTrue(initial.allowsNotification(pkg, "其他通知"))
        val scoped = initial.withAppConversations("chaoxing", setOf(rule))
        val removed = scoped.withAppConversations("chaoxing", emptySet())
        assertFalse(removed.allowsNotification(pkg, rule.name))
        assertFalse(removed.allowsNotification(pkg, "其他通知"))
        assertFalse(removed.allowsNotification(pkg, null))
        val undo = removed.restoreRemoval("chaoxing", rule, 1L, 1L)
        assertTrue(undo.allowsNotification(pkg, rule.name))
        assertFalse(undo.allowsNotification(pkg, "其他通知"))
        assertSame(removed, removed.restoreRemoval("chaoxing", rule, 1L, 2L))
        assertSame(removed, removed.restoreRemoval("custom:deleted", rule, 2L, 2L))
    }

    @Test fun overlappingKeywordCannotReauthorizeRemovedExactConversation() {
        val rule = FollowedConversation("班会群", ConversationMatch.EXACT)
        val keyword = FollowedConversation("班", ConversationMatch.KEYWORD)
        val config = NotificationWhitelistConfig(enabledAppIds = setOf("qq"))
            .withAppConversations("qq", setOf(rule, keyword))
            .withAppConversations("qq", setOf(keyword))
        assertFalse(config.allowsNotification("com.tencent.mobileqq", "班会群(3条新消息)"))
        assertTrue(config.allowsNotification("com.tencent.mobileqq", "班级群"))
        val restored = config.restoreRemoval("qq", rule, 1L, 1L)
        assertTrue(restored.allowsNotification("com.tencent.mobileqq", "班会群"))
        assertTrue(restored.excludedTitles.isEmpty())
    }

    @Test fun clearingDiagnosticsNeverPromisesToCancelAlarms() {
        assertEquals(4, ClearTarget.entries.size)
        ClearTarget.entries.forEach {
            assertTrue(it.warning.contains("不可恢复"))
            assertEquals(it == ClearTarget.ALL, it.warning.contains("撤销"))
            assertEquals(it != ClearTarget.ALL, it.warning.contains("保留待办"))
        }
    }

    @Test fun sixStepTimelineDoesNotLeakChangedTitlesOrMarkFailuresAsSuccess() {
        val trace = ReminderTrace(instance = "t1-v2", taskId = 1L, version = 2, requestCode = 7,
            planned = 52L, happened = 53L, stage = "校验", result = "有效")
        val task = TaskEntity(id = 1L, title = "班会", version = 2)
        assertEquals(listOf("创建","调度","广播","校验","通知","操作"), reminderSteps)
        assertEquals("事项提醒", trace.displayTitle(true, listOf(task)))
        assertEquals("班会", trace.displayTitle(false, listOf(task)))
        assertEquals("事项提醒", trace.displayTitle(false, listOf(task.copy(version = 3))))
        assertFalse(trace.isProblem())
        assertTrue(trace.copy(result = "旧版本拦截").isProblem())
        assertTrue(trace.copy(stage = "通知", result = "无法提交 · 渠道关").isProblem())
        assertTrue(trace.copy(stage = "调度", result = "未调度，待授权精确闹钟").isProblem())
        assertFalse(trace.copy(stage = "通知", result = "已提交系统 · 全屏关").isProblem())
    }

    @Test fun restoreRelayOnlyForExactSavedAddress() {
        val saved = "https://example.org/relay"
        assertTrue(canResumeRelay(saved, saved))
        assertFalse(canResumeRelay(null, saved))
        assertFalse(canResumeRelay(saved, "https://example.org/other"))
        assertFalse(canResumeRelay(saved, "https://other.example.org/relay"))
    }
}
