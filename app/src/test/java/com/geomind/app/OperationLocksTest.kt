package com.geomind.app

import com.geomind.app.domain.OperationLocks
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

class OperationLocksTest {
    @Test fun clearingWaitsForImportAndHoldsBothLocks() = runBlocking {
        val locks = OperationLocks()
        locks.imports.lock()
        val clear = async(start = CoroutineStart.UNDISPATCHED) {
            locks.exclusively {
                assertTrue(locks.imports.isLocked)
                assertTrue(locks.writes.isLocked)
            }
        }
        assertFalse(clear.isCompleted)
        locks.writes.withLock { assertFalse(clear.isCompleted) }
        locks.imports.unlock()
        clear.await()
    }

    @Test fun cancellingClearReleasesImportLock() = runBlocking {
        val locks = OperationLocks()
        locks.writes.lock()
        val clear = launch(start = CoroutineStart.UNDISPATCHED) { locks.exclusively { fail() } }
        assertTrue(locks.imports.isLocked)
        clear.cancelAndJoin()
        locks.writes.unlock()
        assertFalse(locks.imports.isLocked)
    }
}
