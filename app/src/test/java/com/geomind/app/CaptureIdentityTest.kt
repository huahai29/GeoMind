package com.geomind.app

import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.CaptureGuard
import com.geomind.app.service.CaptureMetadata
import com.geomind.app.service.CaptureTicket
import com.geomind.app.service.verifiedConversationKey
import org.junit.Assert.*
import org.junit.Test

class CaptureIdentityTest {
    private val qq = "com.tencent.mobileqq"
    private val display = "同名测试群"

    private fun key(id: String, serial: Long = 0, pkg: String = qq): String =
        requireNotNull(verifiedConversationKey(pkg, pkg, serial, true, true, id, id, id, true))

    @Test fun exactTitleConsentIsNotAuthorizationForUnknownOrOtherConversations() {
        val initial = NotificationWhitelistConfig(enabledAppIds = setOf("qq"))
        val legacy = initial.withAppConversations("qq", setOf(FollowedConversation(display, ConversationMatch.EXACT)))
        val granted = legacy.withAppConversations("qq", setOf(FollowedConversation(display, ConversationMatch.EXACT, key("one"))))
        val guard = CaptureGuard()
        var reads = 0
        fun read(config: NotificationWhitelistConfig, id: String?, summary: Boolean = false, pkg: String = qq) =
            guard.read(CaptureMetadata(pkg, summary), display, config, {}, id) { ++reads }
        assertNull(read(legacy, key("one")))
        assertNull(read(granted, null))
        assertNull(read(granted, key("two")))
        assertNull(read(granted, key("one", serial = 1)))
        assertNull(read(granted, key("one", pkg = "com.tencent.tim"), pkg = "com.tencent.tim"))
        assertNull(read(granted, key("one"), summary = true))
        assertEquals(0, reads)
        assertEquals(1, read(granted, key("one")))
        assertTrue(CaptureTicket(10L, qq, key("one")).valid(10L, true, granted, true))
        assertFalse(CaptureTicket(10L, qq, key("one")).valid(10L, true, granted.withAppConversations("qq", emptySet()), true))
    }

    @Test fun platformEvidenceMustAgreeAndHaveAUserAndParentChannel() {
        fun tryKey(
            owner: String = qq, serial: Long = 0, sameUser: Boolean = true, ranked: Boolean = true,
            declaration: String? = "one", shortcut: String? = "one", channel: String? = "one", parent: Boolean = true
        ) = verifiedConversationKey(qq, owner, serial, sameUser, ranked, declaration, shortcut, channel, parent)

        assertEquals(key("one"), tryKey())
        assertNull(tryKey(owner = "example.owner"))
        assertNull(tryKey(serial = -1))
        assertNull(tryKey(sameUser = false))
        assertNull(tryKey(ranked = false))
        assertNull(tryKey(declaration = null))
        assertNull(tryKey(shortcut = "two"))
        assertNull(tryKey(channel = null))
        assertNull(tryKey(parent = false))
    }
}
