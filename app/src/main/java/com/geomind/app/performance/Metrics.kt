package com.geomind.app.performance

import org.json.JSONObject
import java.io.Writer
import kotlin.math.ceil

internal enum class Metric(val title: String, val unit: String = "μs") {
    FIRST_DRAW("Activity 创建到首次绘制", "ms"),
    HEAP("Java 堆已用", "KiB"),
    FRAME("窗口帧耗时抽样"),
    OCR("截图批次识别"), LOCAL("本地解析"), CLOUD("云端解析"),
    CONFIRM("确认写入"), DISMISS("放弃提议", "次"),
    CONFLICT("同会话冲突已核对", "次"),
    COMPLETION("同会话补全确认", "次"),
    LOCATION("定位"), ROAD("路网请求"), PLAN("路线计算"), HOME("首页顺路计算"),
    BROADCAST("提醒广播相对计划偏差", "ms"), POST("通知提交系统", "次")
}

internal enum class Outcome { OK, FAILED, PARTIAL, CANCELLED, ESTIMATE, EMPTY }
internal enum class Failure { NONE, IO, TIMEOUT, SECURITY, OTHER }

internal data class Sample(
    val timeMs: Long, val metric: Metric, val value: Long, val outcome: Outcome,
    val failure: Failure, val build: String, val model: String, val api: Int
) {
    fun json() = JSONObject().put("timeMs", timeMs).put("metric", metric.name).put("value", value)
        .put("unit", metric.unit).put("outcome", outcome.name).put("failure", failure.name)
        .put("build", build).put("model", model).put("api", api)

    companion object {
        fun decode(raw: String): Sample {
            val o = JSONObject(raw)
            return Sample(o.getLong("timeMs"), Metric.valueOf(o.getString("metric")), o.getLong("value"),
                Outcome.valueOf(o.getString("outcome")), Failure.valueOf(o.getString("failure")),
                o.getString("build"), o.getString("model"), o.getInt("api"))
        }
    }
}

internal data class Summary(
    val metric: Metric, val n: Int, val outcomes: Map<Outcome, Int>,
    val average: Double, val p50: Long, val p95: Long, val max: Long
)

internal fun summarize(rows: List<Sample>) = rows.groupBy { it.metric }.map { (metric, group) ->
    val sorted = group.map { it.value }.sorted()
    fun percentile(p: Double) = sorted[ceil(p * sorted.size).toInt() - 1]
    Summary(metric, group.size, group.groupingBy { it.outcome }.eachCount(), sorted.average(),
        percentile(.50), percentile(.95), sorted.last())
}.sortedBy { it.metric.ordinal }

private fun csvCell(text: String): String {
    val safe = if (text.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'" + text else text
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

internal fun writeReport(out: Writer, rows: List<Sample>, csv: Boolean) {
    if (csv) {
        out.write("\uFEFFtimeMs,metric,value,unit,outcome,failure,build,model,api\r\n")
        for (s in rows) out.write(listOf(s.timeMs, s.metric.name, s.value, s.metric.unit, s.outcome.name,
            s.failure.name, csvCell(s.build), csvCell(s.model), s.api).joinToString(",") + "\r\n")
    } else {
        out.write("[")
        rows.forEachIndexed { index, s ->
            if (index > 0) out.write(",")
            out.write(s.json().toString())
        }
        out.write("]")
    }
}
