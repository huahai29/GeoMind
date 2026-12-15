package com.geomind.app.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A revocation must cancel the actual HTTP continuation, not just notify an asynchronous
 * flow collector. Register before starting any work; cancellation never stops the queue
 * consumer or a newer capture. The monitor is shared with the whitelist writer.
 */
internal class CaptureEpoch(private val monitor: Any = Any()) {
    @Volatile var current: Long = 0
        private set
    private val active = mutableSetOf<Job>()

    fun invalidate() = synchronized(monitor) {
        current++
        active.toList().forEach { it.cancel() }
    }

    suspend fun process(expected: Long, parse: suspend () -> Unit) = coroutineScope {
        val child = launch(start = CoroutineStart.LAZY) { parse() }
        synchronized(monitor) {
            if (expected == current) active.add(child) else child.cancel()
        }
        try {
            child.join() // starts a lazy child only if its generation is still current
        } finally {
            synchronized(monitor) { active.remove(child) }
        }
    }
}
