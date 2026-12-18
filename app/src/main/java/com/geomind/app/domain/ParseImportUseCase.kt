package com.geomind.app.domain

import com.geomind.app.diagnostics.*
import com.geomind.app.GeoMindApplication
import com.geomind.app.service.ImportCaptureGate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.importCompletion
import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.service.NotificationCloudSettings

internal class ParseImportUseCase @javax.inject.Inject constructor(
    private val ctx: GeoMindApplication,
    private val localParser: LocalTaskParser
) {
    suspend operator fun invoke(
        rawText: String, sourceApp: String, messageTimestampMillis: Long?, activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>, referenceTimestampMillis: Long?, ticket: ImportCaptureGate.Ticket,
        trace: Token? = null
    ): List<ParsedProposalItem> {
        currentCoroutineContext().ensureActive()
        flowTrace.mark(trace, if (messageTimestampMillis == null) Step.SOURCE_TIME_UNKNOWN else Step.SOURCE_TIME_KNOWN)
        importCompletion(rawText, sourceApp, messageTimestampMillis,
            referenceTimestampMillis, activeTasks)?.let { flowTrace.mark(trace, Step.LOCAL_COMPLETION); return listOf(it) }
        val gate = NotificationCloudSettings.importGate
        val connection = if (gate.allowsCloud(ticket)) NotificationCloudSettings.connection(ctx) else null
        val router = connection?.router ?: HybridTaskParseRouter(localParser)
        return router.parseTraced(rawText, sourceApp, messageTimestampMillis, activeTasks, knownPlaces,
            referenceTimestampMillis = referenceTimestampMillis,
            polish = com.geomind.app.service.LocalAssistSettings.prefs(ctx).getBoolean("polish", false),
            assist = com.geomind.app.service.LocalAssistSettings.model(ctx),
            probe = trace?.let { t -> { s, n -> flowTrace.mark(t, s, n) } },
            allowCloud = gate.permission(ticket) {
                connection != null && NotificationCloudSettings.isImportConnectionCurrent(ticket, connection)
            }).proposals
    }

}
