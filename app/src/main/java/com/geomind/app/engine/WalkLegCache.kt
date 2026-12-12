package com.geomind.app.engine

/** 仅缓存本次进程内的路网结果，用单调时钟避免系统改时延长有效期。 */
internal class WalkLegCache(
    private val capacity: Int = 128,
    private val ttlNanos: Long = 30L * 60 * 1_000_000_000,
    private val clock: () -> Long = System::nanoTime
) {
    private data class Entry(val writtenAt: Long, val leg: WalkLegMetrics)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    init {
        require(capacity > 0 && ttlNanos > 0)
    }

    @Synchronized
    operator fun get(key: String): WalkLegMetrics? {
        val entry = entries[key] ?: return null
        if (clock() - entry.writtenAt < ttlNanos) return entry.leg
        entries.remove(key)
        return null
    }

    @Synchronized
    operator fun set(key: String, leg: WalkLegMetrics) {
        entries[key] = Entry(clock(), leg)
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun clear() = entries.clear()
}
