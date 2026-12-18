package com.geomind.app.viewmodel

import android.content.Context
import android.net.Uri
import com.geomind.app.diagnostics.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class TraceActions(private val ctx: Context, private val scope: CoroutineScope) {
    val panel = flowTrace.panel
    private val status = MutableStateFlow("")
    val message = status.asStateFlow()
    fun session(on: Boolean) { if (on) flowTrace.start() else flowTrace.stop(); status.value = "" }
    fun samples(on: Boolean) = flowTrace.arm(on)
    fun original(on: Boolean) = flowTrace.armPhoto(on)
    fun edit(id: UUID) = flowTrace.edit(id)
    fun close() = flowTrace.discard()
    fun save(id: UUID, text: String, result: String, expected: String) = flowTrace.save(id, text, result, expected)
    fun delete(id: UUID) = flowTrace.delete(id)
    fun clear() { flowTrace.clear(); status.value = "" }
    fun photoMime(id: UUID) = flowTrace.photo(id)?.mime
    fun deletePhoto(id: UUID) = flowTrace.deletePhoto(id)
    fun export(uri: Uri, ids: Set<UUID>?, combined: Boolean = false) = write {
        DiagnosticExports.write(ctx, uri, ids, combined)
    }
    fun exportPhoto(uri: Uri, id: UUID) = write { DiagnosticExports.writePhoto(ctx, uri, id) }
    private fun write(op: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { op() }
                status.value = "已写入所选文件。"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status.value = "导出失败，请重新选择目标文件。" }
        }
    }
}
