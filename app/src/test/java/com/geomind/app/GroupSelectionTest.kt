package com.geomind.app

import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.NotificationWhitelistConfig
import org.junit.Assert.*
import org.junit.Test

class GroupSelectionTest {
    @Test fun storedExplicitEmptyNeverSelectsDefaultApps() {
        val group = AppGroup.CAMPUS_STUDY
        val initial = NotificationWhitelistConfig()
        val ids = initial.appsInGroup(group).map { it.id }.toSet()
        val explicitEmpty = initial.copy(
            enabledAppIds = initial.enabledAppIds - ids,
            pausedGroupSelections = mapOf(group to emptySet())
        )
        val reopened = explicitEmpty.withGroupToggled(group, true)
        assertFalse(reopened.isGroupEnabled(group))
        assertFalse(reopened.isPackageAllowed("com.chaoxing.mobile"))
        assertEquals(explicitEmpty.enabledAppIds, reopened.enabledAppIds)
    }

    @Test fun removingTheOnlyPausedCustomAppDoesNotEnableAnUnrelatedApp() {
        val group = AppGroup.BILL_LIFE
        val app = CustomMonitoredApp("test.campus.bill", "测试缴费", group)
        val reopened = NotificationWhitelistConfig().withCustomAppAdded(app)
            .withGroupToggled(group, false).withCustomAppRemoved(app.packageName)
            .withGroupToggled(group, true)
        assertFalse(reopened.isGroupEnabled(group))
        assertFalse(reopened.isPackageAllowed("com.eg.android.AlipayGphone"))
        assertFalse(reopened.isPackageAllowed(app.packageName))
    }

    @Test fun clearingEachAppKeepsTheGroupOffAndOtherGroupsUnchanged() {
        val group = AppGroup.CAMPUS_STUDY
        val initial = NotificationWhitelistConfig()
        val cleared = initial.withAppEnabled("chaoxing", false).withAppEnabled("yuketang", false)
        val reopened = cleared.withGroupToggled(group, true)
        assertEquals(emptySet<String>(), reopened.pausedGroupSelections[group])
        assertFalse(reopened.isGroupEnabled(group))
        assertFalse(reopened.isPackageAllowed("com.chaoxing.mobile"))
        assertFalse(reopened.isPackageAllowed("com.xuetangx.ykt"))
        assertTrue(reopened.isPackageAllowed("com.cainiao.wireless"))
    }

    @Test fun newAppSelectionReplacesPausedSelectionsAndCanBeClearedAgain() {
        val group = AppGroup.SOCIAL_GROUP
        val paused = NotificationWhitelistConfig().withAppEnabled("qq", true).withAppEnabled("wechat", true)
            .withGroupToggled(group, false)
        val newlySelected = paused.withAppEnabled("dingtalk", true)
            .withGroupToggled(group, false).withGroupToggled(group, true)
        assertTrue(newlySelected.isPackageAllowed("com.alibaba.android.rimet"))
        assertFalse(newlySelected.isPackageAllowed("com.tencent.mobileqq"))
        assertFalse(newlySelected.isPackageAllowed("com.tencent.mm"))
        assertFalse(newlySelected.withAppEnabled("dingtalk", false)
            .withGroupToggled(group, true).isPackageAllowed("com.alibaba.android.rimet"))
    }

    @Test fun pauseRestoresRemainingCustomSelectionsOnly() {
        val group = AppGroup.BILL_LIFE
        val one = CustomMonitoredApp("test.campus.one", "一", group)
        val two = CustomMonitoredApp("test.campus.two", "二", group)
        val reopened = NotificationWhitelistConfig().withCustomAppAdded(one).withCustomAppAdded(two)
            .withGroupToggled(group, false).withCustomAppRemoved(one.packageName)
            .withGroupToggled(group, true)
        assertTrue(reopened.isPackageAllowed(two.packageName))
        assertFalse(reopened.isPackageAllowed(one.packageName))
        assertFalse(reopened.isPackageAllowed("com.eg.android.AlipayGphone"))
    }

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
