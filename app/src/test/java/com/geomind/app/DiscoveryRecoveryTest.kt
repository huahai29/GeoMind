package com.geomind.app

import com.geomind.app.service.*
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.ui.discoveryBlockReason
import com.geomind.app.ui.matchesDiscoveryFilter
import org.junit.Assert.*
import org.junit.Test

class DiscoveryRecoveryTest {
    private val slot = DiscoverySlot("qq", "com.tencent.mobileqq", 1, "notice")
    private val config = NotificationWhitelistConfig(enabledAppIds = setOf("qq"))

    @Test fun recoveryBoundedAndCancelledOnConnectionOrDisable() {
        assertEquals(listOf(2000L, 6000L, 15000L), recoveryDelays.runningReduce(Long::plus))
        assertTrue(recoveryAllowed(true, false, true))
        assertFalse(recoveryAllowed(true, true, true))
        assertFalse(recoveryAllowed(false, false, true))
        assertFalse(recoveryAllowed(true, false, false))
    }

    @Test fun bindingResetHasItsOwnCooldown() {
        assertTrue(shouldResetBinding(6_000L, null))
        assertFalse(shouldResetBinding(20_999L, 6_000L))
        assertTrue(shouldResetBinding(21_000L, 6_000L))
    }

    @Test fun disconnectedDiscoveryExplainsWhyCandidatesAreUnavailable() {
        assertTrue(discoveryBlockReason(true, true, true, false, false)!!.contains("未连接"))
        assertTrue(discoveryBlockReason(true, true, true, false, true)!!.contains("正在恢复"))
        assertTrue(discoveryBlockReason(true, true, false, false, false)!!.contains("授予"))
        assertNotNull(discoveryBlockReason(true, false, true, true, false))
        assertNull(discoveryBlockReason(true, true, true, true, false))
    }

    @Test fun verifiedPrivateChatUsesShortcutLabelAndKeepsUnnamedVisible() {
        val privateChat = VerifiedConversation("fixture", "好友甲")
        assertEquals("好友甲", privateChat.displayName(null))
        assertEquals("课程群", privateChat.displayName("课程群"))
        assertTrue(matchesDiscoveryFilter(privateChat.displayName(null), "好友"))
        assertFalse(matchesDiscoveryFilter(privateChat.displayName(null), "课程"))
        val unnamed = VerifiedConversation("fixture", null).displayName(null)
        assertEquals(UNNAMED_CONVERSATION, unnamed)
        assertTrue(matchesDiscoveryFilter(unnamed, "好友甲"))
    }

    @Test fun explicitMetadataOnly() {
        assertEquals("测试群", safeHeading("测试群（3条新消息）", null))
        assertNull(safeHeading(null, null))
        assertNull(safeHeading("测试群", "另一群"))
        assertNull(safeHeading("张三：正文", null))
        assertNull(safeHeading("微信", null))
    }

    @Test fun repeatedRefreshSummaryAndPromotion() {
        val pending = PendingHeadings()
        repeat(3) { pending.update(slot, "班群", false, false) }
        pending.update(slot, "其他", false, true)
        assertEquals(mapOf(slot to "班群"), pending.titles.value)
        pending.update(slot, "班群", true, false)
        assertTrue(pending.titles.value.isEmpty())
    }

    @Test fun sameNameSeparatedAndRevoked() {
        val pending = PendingHeadings()
        listOf(slot, slot.copy(user = 2), slot.copy(notification = "another"),
            slot.copy(pkg = "com.tencent.tim"), slot.copy(app = "wechat")).forEach {
            pending.update(it, "测试群", false, false)
        }
        assertEquals(5, pending.titles.value.size)
        pending.retain(setOf("qq"))
        assertEquals(4, pending.titles.value.size)
        pending.retain(emptySet())
        assertTrue(pending.titles.value.isEmpty())
    }

    @Test fun searchCannotAuthorizeBody() {
        val guard = CaptureGuard()
        val title = safeHeading("软件测试群", null)!!
        assertTrue(title.contains("软件"))
        assertTrue(config.isPackageAllowed(slot.pkg))
        guard.read(CaptureMetadata(slot.pkg, false), title, config, { fail() }, null) { fail("正文读取") }
        assertEquals(0, guard.counts.value.reads)
        assertFalse(config.copy(masterListenEnabled = false).isPackageAllowed(slot.pkg))
    }

    @Test fun foregroundOnlyResetsAutomaticCooldown() {
        val gate = RebindThrottle()
        assertFalse(gate.request(0, true, true))
        assertTrue(gate.request(1, true, false))
        assertTrue(gate.request(2, true, false, true))
        gate.foreground()
        assertFalse(gate.request(3, true, false, true))
        assertTrue(gate.request(4, true, false))
        assertFalse(gate.request(5, false, false))
        gate.reset()
        assertFalse(gate.stillWaiting(4, true, false))
    }

    @Test fun revokedOwnerCannotDisconnectReplacement() {
        val session = NotificationListenerReconnect(Any(), { true }, {})
        val old = Any()
        val next = Any()
        session.attach(old)
        session.revoke()
        assertFalse(session.owns(old))
        session.attach(next)
        assertFalse(session.detach(old))
        assertTrue(session.owns(next))
        assertFalse(session.connecting.value)
        assertEquals(0, session.attempt.value)
    }
}
