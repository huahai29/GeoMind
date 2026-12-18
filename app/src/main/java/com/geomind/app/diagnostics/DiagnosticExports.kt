package com.geomind.app.diagnostics

import android.content.Context
import android.net.Uri
import android.os.Build
import com.geomind.app.BuildConfig
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal object DiagnosticExports {
    fun write(context: Context, uri: Uri, sampleIds: Set<UUID>?, combined: Boolean = false) {
        val payload = payload(flowTrace, sampleIds, Build.VERSION.SDK_INT, combined).put("deviceModel", Build.MODEL.take(60))
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(payload.toString(2)) }
    }
    internal fun payload(session: TraceSession, sampleIds: Set<UUID>?, apiLevel: Int, combined: Boolean = false): JSONObject {
        val body = JSONObject().put("schema", 1).put("fixVersion", "3.3.2").put("build", BuildConfig.VERSION_NAME)
            .put("revision", BuildConfig.DIAGNOSTIC_REVISION).put("androidApi", apiLevel)
        if (sampleIds != null) {
            body.put("kind", "reviewed_samples").put("samples", JSONArray().apply {
                val selected = session.panel.value.samples.filter { it.id in sampleIds }
                require(selected.size == sampleIds.size) { "Selected samples expired" }
                selected.forEach { s ->
                    put(JSONObject().put("id", s.id.toString()).put("source", s.entry.name)
                        .put("decisions", JSONArray().apply {
                            s.decisions.forEach { e -> put(JSONObject().put("step", e.step.name)
                                .put("count", e.count).put("elapsedMs", e.elapsedMillis).put("wallMillis", e.wallMillis)) }
                        })
                        .put("detectedCount", s.detectedCount ?: JSONObject.NULL)
                        .put("predictions", JSONArray().apply { s.predicted.forEach { p -> put(JSONObject()
                            .put("action", p.action).put("category", p.category ?: JSONObject.NULL)
                            .put("hasTime", p.hasTime).put("timeUncertain", p.timeUncertain).put("hasPlace", p.hasPlace)) } })
                        .put("maskedInput", s.input).put("predictedFields", s.output).put("userCorrection", s.correction))
                }
            })
        } else {
            body.put("kind", "trace").put("evicted", session.panel.value.evicted).put("events", JSONArray().apply {
                session.events().forEach { e -> put(JSONObject().put("id", e.id.toString()).put("source", e.entry.name)
                    .put("step", e.step.name).put("resultType", e.step.status(e.count)).put("meaning", e.step.explanation()).put("count", e.count).put("wallMillis", e.wallMillis).put("elapsedMs", e.elapsedMillis)) }
            })
        }
        if (combined && sampleIds != null) {
            val trace = payload(session, null, apiLevel)
            body.put("kind", "reviewed_samples_and_trace").put("events", trace.getJSONArray("events"))
                .put("evicted", trace.getLong("evicted"))
        }
        return body
    }

    /** Only invoked for the explicitly armed next single image, never for notifications or shared images. */
    fun retain(context: Context, uri: Uri, token: Token): Boolean {
        if (!token.photo) return false
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0 || result.size() + n > MAX_ORIGINAL) return false
                result.write(buffer, 0, n)
            }
            result.toByteArray()
        } ?: return false
        val mime = when {
            bytes.take(8) == listOf<Byte>(-119, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
            bytes.take(3) == listOf<Byte>(-1, -40, -1) -> "image/jpeg"
            else -> return false
        }
        return flowTrace.keepPhoto(token, Original(bytes, mime))
    }
    fun writePhoto(context: Context, uri: Uri, id: UUID) {
        val entry = requireNotNull(flowTrace.photo(id))
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(entry.bytes) }
    }
}
