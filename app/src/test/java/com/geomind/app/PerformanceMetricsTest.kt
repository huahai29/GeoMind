package com.geomind.app.performance

import java.io.StringWriter
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PerformanceMetricsTest {
    private val sample = Sample(12345, Metric.CLOUD, 2, Outcome.OK, Failure.NONE,
        "test/debug/abc", "设备, \"A\"", 35)

    @Test fun percentilesUseNearestRankAndKeepFailuresVisible() {
        assertTrue(summarize(emptyList()).isEmpty())
        val rows = (1L..20L).map { sample.copy(value = it,
            outcome = if (it == 20L) Outcome.FAILED else Outcome.OK) }
        val summary = summarize(rows.reversed() + sample.copy(metric = Metric.HEAP))
        val cloud = summary.single { it.metric == Metric.CLOUD }
        assertEquals(20, cloud.n)
        assertEquals(10.5, cloud.average, 0.001)
        assertEquals(10L, cloud.p50)
        assertEquals(19L, cloud.p95)
        assertEquals(20L, cloud.max)
        assertEquals(1, cloud.outcomes[Outcome.FAILED])
        assertEquals(2, summary.size)
    }

    @Test fun structuredOutputRoundTripsWithoutExtraFields() {
        val out = StringWriter()
        writeReport(out, listOf(sample, sample.copy(outcome = Outcome.CANCELLED)), false)
        val items = JSONArray(out.toString())
        assertEquals(2, items.length())
        val first = items.getJSONObject(0)
        assertEquals(setOf("timeMs", "metric", "value", "unit", "outcome", "failure", "build", "model", "api"),
            first.keys().asSequence().toSet())
        assertEquals(sample, Sample.decode(first.toString()))
        assertEquals("CANCELLED", items.getJSONObject(1).getString("outcome"))
    }

    @Test fun csvEscapesQuotesAndNeutralizesFormulaPrefixes() {
        val out = StringWriter()
        writeReport(out, listOf(sample, sample.copy(model = "=1+2", value = -9)), true)
        val text = out.toString()
        assertTrue(text.startsWith("\uFEFFtimeMs,"))
        assertTrue(text.contains("\"设备, \"\"A\"\"\""))
        assertTrue(text.contains("\"'=1+2\""))
        assertTrue(text.contains(",-9,"))
    }

    @Test fun disabledProbePreservesControlFlowAndExceptions() {
        assertFalse(Diagnostics.enabled.value)
        assertEquals(42, Diagnostics.measure(Metric.LOCAL) { 42 })
        val expected = IllegalStateException("not logged")
        val error = runCatching { Diagnostics.measure<Unit>(Metric.OCR) { throw expected } }.exceptionOrNull()
        assertSame(expected, error)
    }
}
