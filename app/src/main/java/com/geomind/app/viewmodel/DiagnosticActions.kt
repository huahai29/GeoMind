package com.geomind.app.viewmodel

import android.net.Uri
import com.geomind.app.performance.Diagnostics
import com.geomind.app.performance.Summary
import com.geomind.app.performance.summarize
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class DiagnosticPanel(
    val count: Int = 0,
    val summaries: List<Summary> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null
)

internal class DiagnosticActions(private val scope: CoroutineScope) {
    val enabled = Diagnostics.enabled
    val dropped = Diagnostics.dropped
    val build = Diagnostics.build
    private val state = MutableStateFlow(DiagnosticPanel())
    val panel = state.asStateFlow()

    fun toggle(value: Boolean) {
        Diagnostics.setEnabled(value)
        refresh()
    }

    fun refresh() = runAction { null }
    fun clear() = runAction {
        Diagnostics.clear()
        "已停止采集并清空本机性能记录"
    }
    fun export(uri: Uri, csv: Boolean) = runAction {
        Diagnostics.export(uri, csv)
        "导出完成，请妥善保管文件"
    }

    private fun runAction(action: suspend () -> String?) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, message = null)
        scope.launch {
            try {
                val message = action()
                val rows = Diagnostics.rows()
                state.value = withContext(Dispatchers.Default) {
                    DiagnosticPanel(rows.size, summarize(rows.filter { it.build == build }), message = message)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = DiagnosticPanel(message = "操作失败，请检查可用空间与文件权限")
            }
        }
    }
}
