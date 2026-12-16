package com.geomind.app.domain

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Import may enqueue writes. Acquire in this order only, never hold writes while waiting for imports. */
internal class OperationLocks {
    val writes = Mutex()
    val imports = Mutex()

    suspend fun <T> exclusively(block: suspend () -> T): T =
        imports.withLock { writes.withLock { block() } }
}
