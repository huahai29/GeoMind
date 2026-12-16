package com.geomind.app.domain

import com.geomind.app.GeoMindApplication
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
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
        knownPlaces: List<PlaceEntity>, referenceTimestampMillis: Long?
    ): List<ParsedProposalItem> {
        val connection = if (NotificationCloudSettings.importConsent(ctx) == true)
            NotificationCloudSettings.connection(ctx) else null
        val router = connection?.router ?: HybridTaskParseRouter(localParser)
        return router.parse(rawText, sourceApp, messageTimestampMillis, activeTasks, knownPlaces,
            referenceTimestampMillis = referenceTimestampMillis) {
            connection != null && NotificationCloudSettings.isCurrent(connection) &&
                NotificationCloudSettings.importConsent(ctx) == true
        }.proposals
    }

}
