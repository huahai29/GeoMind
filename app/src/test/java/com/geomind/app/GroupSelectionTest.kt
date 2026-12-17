package com.geomind.app

import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.NotificationWhitelistConfig
import org.junit.Assert.*
import org.junit.Test

class GroupSelectionTest {
    @Test fun pausingTwiceKeepsEveryCustomSelection() {
        val config = NotificationWhitelistConfig()
        val group = AppGroup.SOCIAL_GROUP
        val ids = config.appsInGroup(group).take(2).map { it.id }.toSet()
        assertEquals(2, ids.size)
        val initial = config.copy(enabledAppIds = ids)
        val paused = initial.withGroupToggled(group, false).withGroupToggled(group, false)
        assertFalse(paused.isGroupEnabled(group))
        assertEquals(ids, paused.pausedGroupSelections[group])
        assertEquals(ids, paused.withGroupToggled(group, true).enabledAppIds)
    }
}
