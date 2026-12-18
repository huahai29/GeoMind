package com.geomind.app.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A replacement waits for native recognition to release the previous batch's bitmap. */
internal class OcrImportCoordinator(
    private val scope: CoroutineScope,
    private val imports: Mutex
) {
    private var current: Job? = null
    private val _active = MutableStateFlow(false)
    val active = _active.asStateFlow()

    @Synchronized
    fun submit(onCancelled: () -> Unit = {}, block: suspend () -> Unit) {
        val previous = current
        val next = scope.launch(start = CoroutineStart.LAZY) { imports.withLock { block() } }
        current = next
        _active.value = true
        previous?.cancel()
        next.invokeOnCompletion { cause ->
            if (cause is kotlinx.coroutines.CancellationException) onCancelled()
            synchronized(this) {
                if (current === next) {
                    current = null
                    _active.value = false
                }
            }
        }
        next.start()
    }

    @Synchronized
    fun cancel() {
        val job = current
        current = null
        _active.value = false
        job?.cancel()
    }
}
