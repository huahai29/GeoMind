package com.geomind.app.performance

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PerformanceStorageTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun boundedHistorySurvivesReopenAndClear() {
        val name = "test-performance-${System.nanoTime()}.db"
        try {
            SampleStore(app, name).use { store ->
                val db = store.writableDatabase
                db.beginTransaction()
                try {
                    val sample = Sample(1, Metric.LOCAL, 1, Outcome.OK, Failure.NONE, "test", "model", 34)
                    repeat(10_001) { store.append(sample.copy(value = it.toLong())) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            SampleStore(app, name).use { store ->
                val rows = store.snapshot()
                assertEquals(10_000, rows.size)
                assertEquals(1L, rows.first().value)
                assertEquals(10_000L, rows.last().value)
                store.clear()
                assertTrue(store.snapshot().isEmpty())
            }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun stopAndClearRejectOldMeasurements() = runBlocking {
        org.junit.Assume.assumeTrue(com.geomind.app.BuildConfig.ENABLE_DIAGNOSTICS)
        org.junit.Assume.assumeTrue(!Diagnostics.enabled.value && Diagnostics.rows().isEmpty())
        try {
            Diagnostics.record(Metric.LOCAL)
            assertTrue(Diagnostics.rows().isEmpty())
            Diagnostics.setEnabled(true)
            Diagnostics.measure(Metric.LOCAL) { 1 }
            Diagnostics.setEnabled(false)
            Diagnostics.record(Metric.OCR)
            assertEquals(listOf(Metric.LOCAL), Diagnostics.rows().map { it.metric })
            Diagnostics.setEnabled(true)
            Diagnostics.measure(Metric.LOCAL) {
                Diagnostics.clear()
                Diagnostics.setEnabled(true)
            }
            assertTrue(Diagnostics.rows().isEmpty())
        } finally {
            Diagnostics.clear()
        }
    }
}
