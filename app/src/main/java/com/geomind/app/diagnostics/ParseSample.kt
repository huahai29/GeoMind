package com.geomind.app.diagnostics

import com.geomind.app.engine.ParsedProposalItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun finishImport(trace: Token?, rows: List<ParsedProposalItem>, allOcrFailed: Boolean = false, input: () -> String) {
    if (trace == null) return
    if (allOcrFailed) {
        flowTrace.mark(trace, Step.FAILED)
        return
    }
    flowTrace.mark(trace, Step.UNCERTAIN_TIME, rows.count { it.timeUncertain })
    flowTrace.mark(trace, if (rows.isEmpty()) Step.NO_RESULT else Step.RESULT, rows.size)
    if (!trace.sample) return
    // Don't traverse targetTask, candidates, evidence, source labels, notification bodies or IDs.
    val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
    val predicted = rows.take(25).map { p -> Prediction(p.action.name, p.patch.category?.name, p.timeUncertain,
        p.patch.deadlineMillis != null, !p.patch.placeKeyword.isNullOrBlank()) }
    val fields = rows.take(25).mapIndexed { i, p ->
        val title = Scrubber.clean(p.patch.title.orEmpty().take(140))
        val place = Scrubber.clean(p.patch.placeKeyword.orEmpty().take(100))
        val time = p.patch.deadlineMillis?.let { fmt.format(Date(it)) } ?: "未解析"
        "#${i + 1} ${p.routeLayer} ${p.action} | 标题=$title | 地点=$place | 时间=$time | 详情=${Scrubber.clean(p.patch.detailAppend.orEmpty().take(240))} | 待核对=${p.timeUncertain}"
    }
    flowTrace.offer(trace, input(), "候选 ${rows.size} 条（最多列出 25 条）\n" + fields.joinToString("\n"), predicted, rows.size)
}
