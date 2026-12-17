package com.geomind.app

import android.app.Notification
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.geomind.app.engine.ConversationMatch
import com.geomind.app.engine.FollowedChatApp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.AndroidCaptureReader
import com.geomind.app.service.CaptureGuard
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Android Bundle fixtures only. No listener grant, notification post or real message needed. */
@RunWith(AndroidJUnit4::class)
class AndroidCaptureReaderTest {
    private class ObservedText(private val data: String) : CharSequence by data {
        var conversions = 0
        override fun toString(): String = data.also { conversions++ }
    }

    @Test fun unauthorizedBodiesAreUntouchedAndDiagnosticsContainOnlyPresenceFlags() {
        for (app in FollowedChatApp.entries) {
            val pkg = app.packages.first()
            val guard = CaptureGuard().apply { diagnostics(true) }
            val config = NotificationWhitelistConfig(enabledAppIds = setOf(app.appId))
                .withAppConversations(app.appId, setOf(FollowedConversation("项目组", ConversationMatch.EXACT, "fixture-allowed")))
            val sentinel = ObservedText("合成正文")
            val notification = Notification().apply {
                extras = Bundle().apply {
                    putString(Notification.EXTRA_TITLE, "项目组")
                    putString(Notification.EXTRA_TITLE_BIG, "项目组")
                    putString(Notification.EXTRA_SUB_TEXT, "项目组")
                    putString(Notification.EXTRA_CONVERSATION_TITLE, "其他群")
                    putCharSequence(Notification.EXTRA_TEXT, sentinel)
                    putCharSequence(Notification.EXTRA_BIG_TEXT, sentinel)
                    putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf<CharSequence>(sentinel))
                    putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(Bundle().apply {
                        putCharSequence("text", sentinel)
                        putLong("time", 500L)
                    }))
                }
            }
            val discovered = mutableListOf<String?>()
            fun read(key: String? = null) = AndroidCaptureReader.read(notification, pkg, 1000L, config, guard, key) { discovered += it }
            assertNull(read())
            assertTrue(discovered.isEmpty())
            // Even a verified envelope with an identical display title needs its own grant.
            notification.extras.putString(Notification.EXTRA_CONVERSATION_TITLE, "项目组")
            assertNull(read("fixture-same-name-different-id"))
            assertEquals(listOf("项目组"), discovered)
            notification.flags = Notification.FLAG_GROUP_SUMMARY
            notification.extras.putString(Notification.EXTRA_CONVERSATION_TITLE, "项目组")
            assertNull(AndroidCaptureReader.candidate(notification, pkg, config))
            assertNull(read())
            assertEquals(1, discovered.size)
            notification.flags = 0
            notification.extras.remove(Notification.EXTRA_CONVERSATION_TITLE)
            assertNull(read()) // MessagingStyle sender matches the rule but the chat is unknown.
            assertEquals(0, sentinel.conversions)
            assertEquals(0, guard.counts.value.reads)
            assertTrue(guard.counts.value.records.any { it.fields.styleConversation })
            val snapshot = guard.counts.value.records.toString()
            for (value in listOf("其他群", "项目组", "合成正文")) assertFalse(snapshot.contains(value))

            // Positive control: the same reader really reaches the body when authorized.
            notification.extras.remove(Notification.EXTRA_MESSAGES)
            assertNotNull(read("fixture-allowed"))
            assertTrue(sentinel.conversions > 0)
            assertEquals(1, guard.counts.value.reads)
        }
    }
}
