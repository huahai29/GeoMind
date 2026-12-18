package com.geomind.app.domain

import android.content.Context
import com.geomind.app.data.TaskRepository
import com.geomind.app.engine.LocalIntentPasteExperiment
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.PortableIntentClassifier
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Independent of ParseImportUseCase, import tickets, proposal queues, and writer locks. */
internal class PreviewPasteIntentUseCase @Inject constructor(
    @ApplicationContext context: Context,
    private val tasks: TaskRepository,
    parser: LocalTaskParser
) {
    private val experiment = LocalIntentPasteExperiment(parser) {
        context.assets.open(PortableIntentClassifier.ASSET_PATH)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    suspend operator fun invoke(
        text: String, source: String, sentAt: Long?, modelEnabled: Boolean
    ): LocalIntentPasteExperiment.Preview {
        if (text.length > LocalIntentPasteExperiment.MAX_INPUT_LENGTH) {
            return LocalIntentPasteExperiment.Preview(modelStatus = LocalIntentPasteExperiment.Status.TOO_LONG)
        }
        val existing = tasks.proposalTasks()
        val places = tasks.allPlaces()
        return withContext(Dispatchers.Default) {
            val coroutine = currentCoroutineContext()
            experiment.run(text, source, sentAt, existing, places, modelEnabled) { coroutine.ensureActive() }
        }
    }
}
