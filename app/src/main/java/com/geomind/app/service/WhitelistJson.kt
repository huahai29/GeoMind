package com.geomind.app.service

import com.geomind.app.engine.*
import org.json.JSONArray
import org.json.JSONObject

internal fun serializeCustomApps(apps: List<CustomMonitoredApp>): String {
    val arr = JSONArray()
    apps.forEach { app ->
        arr.put(
            JSONObject().apply {
                put("pkg", app.packageName)
                put("name", app.displayName)
                put("group", app.group.name)
            }
        )
    }
    return arr.toString()
}

internal fun parseCustomApps(raw: String?): List<CustomMonitoredApp> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pkg = obj.optString("pkg").trim()
                val name = obj.optString("name").trim()
                val group = runCatching { AppGroup.valueOf(obj.optString("group")) }.getOrNull()
                if (pkg.isNotEmpty() && name.isNotEmpty() && group != null) {
                    add(CustomMonitoredApp(pkg, name, group))
                }
            }
        }
    }.getOrDefault(emptyList())
}

internal fun serializeAppConversations(map: Map<String, Set<FollowedConversation>>): String {
    val root = JSONObject()
    map.forEach { (appId, entries) ->
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("name", entry.name)
                    put("match", entry.match.name)
                    put("conversationKey", entry.conversationKey)
                }
            )
        }
        root.put(appId, arr)
    }
    return root.toString()
}

internal fun parseAppConversations(raw: String?): Map<String, Set<FollowedConversation>> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        val root = JSONObject(raw)
        buildMap {
            val keys = root.keys()
            while (keys.hasNext()) {
                val appId = keys.next()
                val arr = root.optJSONArray(appId) ?: continue
                val set = LinkedHashSet<FollowedConversation>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val match = runCatching { ConversationMatch.valueOf(obj.optString("match")) }
                        .getOrDefault(ConversationMatch.EXACT)
                    val key = obj.optString("conversationKey").takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                    if (name.isNotEmpty()) set.add(FollowedConversation(name, match, key))
                }
                put(appId, set)
            }
        }
    }.getOrDefault(emptyMap())
}
