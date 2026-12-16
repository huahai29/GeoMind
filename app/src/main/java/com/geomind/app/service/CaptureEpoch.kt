package com.geomind.app.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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

    suspend fun process(expected: Long, parse: suspend () -> Unit) {
        runIfCurrent(expected, parse)
    }

    suspend fun <T> runIfCurrent(expected: Long, parse: suspend () -> T): T? = coroutineScope {
        val child = async(start = CoroutineStart.LAZY) { parse() }
        synchronized(monitor) {
            if (expected == current) active.add(child) else child.cancel()
        }
        try {
            child.await() // starts a lazy child only if its generation is still current
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current == expected) throw e
            null
        } finally {
            synchronized(monitor) { active.remove(child) }
        }
    }
}
