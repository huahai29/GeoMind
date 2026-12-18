package com.geomind.app

import android.content.SharedPreferences
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.service.NotificationAppSelectionPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class NotificationAppSelectionPreferencesTest {
    private fun load(
        prefs: SharedPreferences,
        custom: List<CustomMonitoredApp> = emptyList()
    ): NotificationWhitelistConfig {
        val selection = NotificationAppSelectionPreferences.read(prefs, custom)
        return NotificationWhitelistConfig(
            enabledAppIds = selection.enabledAppIds,
            pausedGroupSelections = selection.pausedGroupSelections,
            customApps = custom
        )
    }

    @Test fun absentAndEmptyAreDistinctAfterTheFirstSave() {
        val disk = PreferenceData()
        val group = AppGroup.CAMPUS_STUDY
        val initial = load(disk.read())
        disk.write(initial.withAppEnabled("chaoxing", false).withAppEnabled("yuketang", false))
        val reloaded = load(disk.read())
        assertFalse(reloaded.withGroupToggled(group, true).isGroupEnabled(group))
        assertEquals(emptySet<String>(), reloaded.pausedGroupSelections[group])
        assertFalse(reloaded.isPackageAllowed("com.chaoxing.mobile"))
        assertTrue(reloaded.isPackageAllowed("com.cainiao.wireless"))
        // An unrelated save must not turn another genuinely brand-new group into an explicit empty.
        assertTrue(reloaded.withGroupToggled(AppGroup.SOCIAL_GROUP, true).isPackageAllowed("com.tencent.mobileqq"))
    }

    @Test fun reloadingRestoresOnlyValidPausedSelections() {
        val group = AppGroup.BILL_LIFE
        val app = CustomMonitoredApp("test.campus.bill", "单独自定义应用", group)
        val disk = PreferenceData()
        disk.write(load(disk.read()).withCustomAppAdded(app).withGroupToggled(group, false))
        assertTrue(load(disk.read(), listOf(app)).withGroupToggled(group, true).isPackageAllowed(app.packageName))
        val missing = load(disk.read()).withGroupToggled(group, true)
        assertFalse(missing.isGroupEnabled(group))
        assertFalse(missing.isPackageAllowed("com.eg.android.AlipayGphone"))
    }

    @Test fun legacyAppAndGroupKeysDoNotReauthorizeInactiveGroups() {
        val disk = PreferenceData(mapOf(
            "enabled_apps" to setOf("sms", "qq", "unknown"),
            "enabled_groups" to setOf("SHOPPING_DELIVERY"),
            "paused_apps_BILL_LIFE" to setOf("alipay")
        ))
        val upgraded = load(disk.read())
        assertEquals(setOf("sms"), upgraded.enabledAppIds)
        assertFalse(upgraded.withGroupToggled(AppGroup.SOCIAL_GROUP, true).isGroupEnabled(AppGroup.SOCIAL_GROUP))
        assertTrue(upgraded.withGroupToggled(AppGroup.BILL_LIFE, true).isPackageAllowed("com.eg.android.AlipayGphone"))
        disk.write(upgraded)
        assertEquals(upgraded, load(disk.read()))
        assertFalse(load(PreferenceData(mapOf("enabled_apps" to emptySet<String>())).read())
            .withGroupToggled(AppGroup.CAMPUS_STUDY, true).isGroupEnabled(AppGroup.CAMPUS_STUDY))
    }

    /** Copies disk data into new readers, like loading the same preferences on a new process. */
    private class PreferenceData(initial: Map<String, Any> = emptyMap()) {
        private val values = initial.toMutableMap()
        fun read(): SharedPreferences {
            val snapshot = values.toMap()
            return proxy(SharedPreferences::class.java) { method, args ->
                when (method) {
                    "getBoolean", "getStringSet" -> snapshot[args[0]] ?: args[1]
                    else -> error(method)
                }
            }
        }
        fun write(config: NotificationWhitelistConfig) {
            val editor = proxy(SharedPreferences.Editor::class.java) { method, args ->
                when (method) {
                    "putBoolean", "putStringSet" -> {
                        val key = args[0] as String
                        val value = args[1]
                        if (value == null) values.remove(key) else values[key] = value
                    }
                    "remove" -> values.remove(args[0] as String)
                    else -> error(method)
                }
                null
            }
            NotificationAppSelectionPreferences.write(editor, config)
        }
    }

    companion object {
        private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { instance, method, args ->
                call(method.name, args ?: emptyArray())
                    ?: instance.takeIf { method.returnType == type }
            })!!
    }
}
