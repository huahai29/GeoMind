package com.geomind.app.engine

import java.security.MessageDigest

/** 群聊通知常携带历史记录。只在内存中保存有上限的摘要，不保留原文。 */
internal class NotificationReplayFilter(private val capacity: Int = 512) {
    private val seen = LinkedHashMap<String, Long>(16, 0.75f, true)
    private val digest = MessageDigest.getInstance("SHA-256")

    @Synchronized
    fun duplicate(source: String, body: String, sentAt: Long?, now: Long): Boolean {
        val hash = String(digest.digest(body.toByteArray()), Charsets.ISO_8859_1)
        val key = "$source|$sentAt|$hash"
        val prior = seen[key]
        if (prior != null && (sentAt != null || now - prior in 0L until 5_000L)) return true
        seen[key] = now
        if (seen.size > capacity) seen.remove(seen.keys.first())
        return false
    }
}
