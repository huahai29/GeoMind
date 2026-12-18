package com.geomind.app.diagnostics

import com.geomind.app.engine.LocalIntentPasteExperiment
import kotlin.math.roundToInt

/** Observes completed user-triggered trial; never changes the parser, scores or route. */
internal fun tracePreview(t: Token?, input: String, preview: LocalIntentPasteExperiment.Preview,
                          session: TraceSession = flowTrace) {
    if (t == null) return
    fun mark(step: Step, n: Int = 1) = session.mark(t, step, n)
    fun ppm(x: Double) = (x.coerceIn(0.0, 1.0) * 1_000_000).roundToInt()
    mark(Step.L1, preview.localCount)
    when (preview.modelStatus) {
        LocalIntentPasteExperiment.Status.OFF -> Unit
        LocalIntentPasteExperiment.Status.NO_FRAGMENTS -> mark(Step.AB_NO_FRAGMENTS)
        LocalIntentPasteExperiment.Status.MODEL_UNAVAILABLE -> mark(Step.AB_UNAVAILABLE)
        LocalIntentPasteExperiment.Status.TOO_LONG -> mark(Step.AB_TOO_LONG)
        LocalIntentPasteExperiment.Status.SCORED -> {
            mark(Step.AB_SCORED, preview.scoredCount)
            mark(Step.AB_NO_FEATURES, preview.noFeaturesCount)
            mark(Step.AB_HINTS, preview.hintCount)
            preview.threshold?.let { mark(Step.AB_THRESHOLD_PPM, ppm(it)) }
            preview.scores.forEach { mark(Step.ASSIST_SCORE, ppm(it)) }
            preview.hints.forEach { mark(Step.AB_SHOWN_SCORE_PPM, ppm(it.score)) }
        }
    }
    if (preview.skippedSensitive > 0) mark(Step.AB_SKIPPED, preview.skippedSensitive)
    if (t.sample) session.offer(t, input, buildString {
        appendLine("模型：${preview.modelStatus} · L1：${preview.localCount} 条 · 模型提示：${preview.hintCount} 条（不等于事项）")
        preview.localTitles.forEach { appendLine("L1：" + Scrubber.clean(it)) }
        preview.hints.forEach { appendLine("小模型 (" + ppm(it.score) / 10000.0 + "%)：" + Scrubber.clean(it.maskedText)) }
    }, count = preview.localCount)
}
