package com.geomind.app

import com.geomind.app.service.NotificationCaptureStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCaptureStoreTest {
    @Test
    fun burstCountsOverflowWithoutCountingItAsParsedAndRejectsPreResetMetrics() {
        val store = NotificationCaptureStore
        store.clearMetricsAndPending()
        try {
            val generation = store.generation
            val metrics = store.metricsGeneration
            repeat(32) { store.recordMetric(generation, metrics, "fixture", isCompleteBody = true, latencyMs = 20) }
            repeat(8) { store.recordMetric(generation, metrics, "fixture", isCompleteBody = true, queueFull = true) }

            val result = store.sourceMetrics.value.single()
            assertEquals(40, result.receivedCount)
            assertEquals(40, result.completeBodyCount)
            assertEquals(8, result.queueFullCount)
            assertEquals(20L, result.avgLatencyMs)

            store.clearMetrics()
            store.recordMetric(generation, metrics, "fixture", isEmptyShell = true)
            assertTrue(store.sourceMetrics.value.isEmpty())
            assertEquals(generation, store.generation)
        } finally {
            store.clearMetricsAndPending()
        }
    }

    @Test
    fun observedDialogTitlesCleanCountSuffixesDeduplicateAndIgnoreShells() {
        val store = NotificationCaptureStore
        store.clearMetricsAndPending()
        try {
            store.recordObservedDialogTitle(null, "qq", "你收到了一条新消息")
            store.recordObservedDialogTitle(null, "qq", "QQ(3条新消息)")
            store.recordObservedDialogTitle(null, "qq", "软件2301通知群(3条新消息)")
            store.recordObservedDialogTitle(null, "qq", "软件2301通知群[2条]")
            store.recordObservedDialogTitle(null, "qq", "[1条] 实验室值日群")

            assertEquals(
                listOf("实验室值日群", "软件2301通知群"),
                store.observedDialogTitles.value["qq"]
            )
        } finally {
            store.clearMetricsAndPending()
        }
    }
}
