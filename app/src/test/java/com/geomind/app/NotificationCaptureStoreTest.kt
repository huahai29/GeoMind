package com.geomind.app

import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.TaskPatch
import com.geomind.app.service.NotificationCaptureStore
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NotificationCaptureStoreTest {
    @Test
    fun clearingRejectsOldCapturesWhileResettingMetricsPreservesPendingItems() {
        val store = NotificationCaptureStore
        store.clearMetricsAndPending()
        val current = ParsedProposalItem(
            action = ProposalAction.CREATE, patch = TaskPatch(title = "测试事项"), evidenceQuote = "测试正文",
            sourceApp = "测试通知", sourceTimestampMillis = null
        )
        try {
            val generation = store.generation
            store.pushIncomingProposals(listOf(current), expectedGeneration = generation)
            store.clearMetrics()
            assertEquals(listOf(current), store.incomingProposals.value)

            store.clearMetricsAndPending()
            store.pushIncomingProposals(listOf(current), expectedGeneration = generation)
            assertEquals(emptyList<ParsedProposalItem>(), store.incomingProposals.value)
            store.pushIncomingProposals(listOf(current), expectedGeneration = store.generation)
            assertEquals(listOf(current), store.consumeIncomingProposals())
        } finally {
            store.clearMetricsAndPending()
        }
    }

    @Test
    fun concurrentNotificationsAreDeliveredExactlyOnceWhileQueueIsDrained() {
        val store = NotificationCaptureStore
        val producerCount = 4
        val batchSize = 100
        val start = CyclicBarrier(producerCount + 1)
        val executor = Executors.newFixedThreadPool(producerCount + 1)
        store.consumeIncomingProposals()
        try {
            val producers = List(producerCount) { producer ->
                executor.submit {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(batchSize) { index ->
                        val proposal = ParsedProposalItem(
                            action = ProposalAction.CREATE,
                            patch = TaskPatch(title = "测试事项"),
                            evidenceQuote = "$producer-$index",
                            sourceApp = "测试通知",
                            sourceTimestampMillis = null
                        )
                        store.pushIncomingProposals(listOf(proposal))
                    }
                }
            }
            val consumer = executor.submit<List<ParsedProposalItem>> {
                start.await(5, TimeUnit.SECONDS)
                buildList {
                    repeat(batchSize) { addAll(store.consumeIncomingProposals()) }
                }
            }
            producers.forEach { it.get(5, TimeUnit.SECONDS) }
            val received = consumer.get(5, TimeUnit.SECONDS) + store.consumeIncomingProposals()
            assertEquals(producerCount * batchSize, received.size)
            assertEquals(received.size, received.map { it.evidenceQuote }.toSet().size)
        } finally {
            executor.shutdownNow()
            store.consumeIncomingProposals()
        }
    }
}
