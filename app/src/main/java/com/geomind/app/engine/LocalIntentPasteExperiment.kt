package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskEntity
import org.json.JSONException
import java.io.IOException

/** The manual paste experiment has no way to enqueue, write, or make requests. */
internal class LocalIntentPasteExperiment(
    private val localParser: LocalTaskParser,
    private val readModelJson: () -> String
) {
    private val model by lazy {
        try {
            PortableIntentClassifier.fromJson(readModelJson())
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    enum class Status { OFF, SCORED, NO_FRAGMENTS, MODEL_UNAVAILABLE, TOO_LONG }

    data class Hint(val maskedText: String, val score: Double)

    data class Preview(
        val localCount: Int = 0,
        val localTitles: List<String> = emptyList(),
        val modelStatus: Status = Status.OFF,
        val hints: List<Hint> = emptyList(),
        val hintCount: Int = 0,
        val scoredCount: Int = 0,
        val noFeaturesCount: Int = 0,
        val skippedSensitive: Int = 0,
        val threshold: Double? = null,
        val scores: List<Double> = emptyList()
    )

    fun run(
        rawText: String,
        source: String,
        sentAt: Long?,
        tasks: List<TaskEntity>,
        places: List<PlaceEntity>,
        modelEnabled: Boolean,
        checkActive: () -> Unit = {}
    ): Preview {
        if (rawText.length > MAX_INPUT_LENGTH) return Preview(modelStatus = Status.TOO_LONG)
        val local = mutableListOf<ParsedProposalItem>()
        val fragments = linkedMapOf<String, String>()
        var skippedSensitive = 0
        for (segment in localParser.pastedSegments(rawText, sentAt)) {
            checkActive()
            val results = localParser.parse(segment.text, source, segment.sent, tasks, places, segment.reference)
            local.addAll(results.map { it.copy(sourceType = SourceType.SHARE_TEXT) })
            if (!modelEnabled) continue
            // Check before splitting so a detached value cannot become a candidate.
            if (isCredential(segment.text)) {
                skippedSensitive++
                continue
            }
            val covered = results.asSequence().filter(::hasReliableCoverage)
                .map { ChangeIntent.canonical(it.evidenceQuote) }.filter(String::isNotEmpty).toSet()
            for (fragment in localParser.clausesForPasteExperiment(segment)) {
                val key = ChangeIntent.canonical(fragment)
                if (key.isEmpty() || key in covered || key in fragments) continue
                // A credential is never an extra model candidate, even though inference is offline.
                if (isCredential(fragment)) skippedSensitive++ else fragments[key] = fragment
            }
        }
        val masker = PrivacyMasker.MaskSession()
        val proposals = local.distinctProposals()
        val preview = Preview(
            localCount = proposals.size,
            localTitles = proposals.take(MAX_SHOWN).map { item ->
                val title = item.patch.title ?: item.subject ?: "待核对提议"
                if (isCredential(title)) "敏感内容已隐藏" else masker.maskText(title).take(80)
            },
            skippedSensitive = skippedSensitive
        )
        if (!modelEnabled) return preview
        if (fragments.isEmpty()) return preview.copy(modelStatus = Status.NO_FRAGMENTS)
        checkActive()
        val classifier = model ?: return preview.copy(modelStatus = Status.MODEL_UNAVAILABLE)
        return scoreFragments(preview, fragments.values, classifier, masker, checkActive)
    }

    private fun scoreFragments(
        preview: Preview,
        fragments: Collection<String>,
        classifier: PortableIntentClassifier,
        masker: PrivacyMasker.MaskSession,
        checkActive: () -> Unit
    ): Preview {
        val hints = mutableListOf<Hint>()
        val scores = mutableListOf<Double>()
        var noFeatures = 0
        var count = 0
        for (fragment in fragments) {
            checkActive()
            val score = classifier.score(fragment)
            if (score != null && scores.size < 100) scores.add(score.value)
            when {
                score == null -> noFeatures++
                score.isCandidate -> {
                    count++
                    if (hints.size < MAX_SHOWN) {
                        hints.add(Hint(masker.maskText(fragment).take(100), score.value))
                    }
                }
            }
        }
        return preview.copy(
            modelStatus = Status.SCORED,
            hints = hints,
            hintCount = count,
            scoredCount = fragments.size - noFeatures,
            noFeaturesCount = noFeatures,
            scores = scores, threshold = classifier.threshold
        )
    }

    private fun isCredential(text: String) =
        com.geomind.app.diagnostics.Scrubber.containsCredential(text)

    private fun hasReliableCoverage(item: ParsedProposalItem): Boolean =
        when (ChangeIntent.decision(item)) {
            RouteDecision.IGNORE, RouteDecision.NEED_CLOUD -> false
            else -> true
        }

    companion object {
        const val MAX_INPUT_LENGTH = 8_000
        private const val MAX_SHOWN = 5
    }
}
