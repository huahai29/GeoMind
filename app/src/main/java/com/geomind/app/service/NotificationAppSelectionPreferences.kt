package com.geomind.app.service

import android.content.SharedPreferences
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.CustomMonitoredApp
import com.geomind.app.engine.MonitoredAppCatalog
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.migrateEnabledNotificationApps

/** Only persists app selection; conversation authorization remains in the store. */
internal object NotificationAppSelectionPreferences {
    private const val APPS = "enabled_apps"
    private const val LEGACY_GROUPS = "enabled_groups"
    private const val PAUSED_PREFIX = "paused_apps_"
    private const val EXPLICIT_EMPTY_SUPPORTED = "explicit_empty_app_groups"

    data class Selection(
        val enabledAppIds: Set<String>,
        val pausedGroupSelections: Map<AppGroup, Set<String>>
    )

    fun read(prefs: SharedPreferences, customApps: List<CustomMonitoredApp>): Selection {
        val savedApps = prefs.getStringSet(APPS, null)
        val legacyGroups = prefs.getStringSet(LEGACY_GROUPS, null)
        // On upgrade an inactive group with no snapshot might have been explicitly cleared.
        val ambiguousLegacyState = !prefs.getBoolean(EXPLICIT_EMPTY_SUPPORTED, false) &&
            (savedApps != null || legacyGroups != null)
        val appsByGroup = (MonitoredAppCatalog.allApps + customApps.map { it.toDescriptor() }).groupBy { it.group }
        val allowed = (savedApps ?: MonitoredAppCatalog.defaultEnabledAppIds()).toSet()
        val allowedStandard = migrateEnabledNotificationApps(allowed, legacyGroups)
            .intersect(MonitoredAppCatalog.allApps.map { it.id }.toSet())
        val allowedCustom = customApps.filter {
            it.id in allowed && (legacyGroups == null || it.group.name in legacyGroups)
        }.map { it.id }
        val enabled = allowedStandard + allowedCustom
        val paused = AppGroup.entries.mapNotNull { group ->
            val ids = appsByGroup[group].orEmpty().map { it.id }.toSet()
            val saved = prefs.getStringSet(PAUSED_PREFIX + group.name, null)
            when {
                ids.any { it in enabled } -> null
                saved != null -> group to saved.intersect(ids)
                ambiguousLegacyState -> group to emptySet()
                else -> null
            }
        }.toMap()
        return Selection(enabled, paused)
    }

    fun write(editor: SharedPreferences.Editor, config: NotificationWhitelistConfig) {
        editor.putStringSet(APPS, config.enabledAppIds)
            .putBoolean(EXPLICIT_EMPTY_SUPPORTED, true)
            .remove(LEGACY_GROUPS)
        AppGroup.entries.forEach { group ->
            // null removes the key; empty writes a real, deliberately empty selection.
            editor.putStringSet(PAUSED_PREFIX + group.name, config.pausedGroupSelections[group])
        }
    }
}
