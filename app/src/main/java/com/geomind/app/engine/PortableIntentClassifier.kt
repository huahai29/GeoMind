package com.geomind.app.engine

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** Read-only CPU inference for the frozen model export; has no Android or network dependencies. */
internal class PortableIntentClassifier private constructor(
    private val vocabulary: Map<String, Int>,
    private val idf: DoubleArray,
    private val weights: DoubleArray,
    private val bias: Double,
    private val minN: Int,
    private val maxN: Int,
    val threshold: Double
) {
    data class Score(val value: Double, val isCandidate: Boolean)

    /** Null denotes no in-vocabulary n-gram; the intercept alone must not create a candidate. */
    fun score(text: String): Score? {
        val points = normalize(text).codePoints().toArray()
        val counts = mutableMapOf<Int, Int>()
        for (n in minN..maxN) {
            for (start in 0..(points.size - n)) {
                val index = vocabulary[String(points, start, n)] ?: continue
                counts[index] = (counts[index] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return null

        var squaredNorm = 0.0
        var dot = 0.0
        for ((index, count) in counts) {
            val value = (1.0 + ln(count.toDouble())) * idf[index]
            squaredNorm += value * value
            dot += weights[index] * value
        }
        val z = bias + dot / sqrt(squaredNorm)
        val score = if (z >= 0) 1.0 / (1.0 + exp(-z)) else exp(z).let { it / (1.0 + it) }
        return Score(score, score >= threshold)
    }

    companion object {
        const val ASSET_PATH = "intent-experiment/model-v0.3.json"
        private const val SCHEMA = "geomind-intent-logreg-v1"
        private const val NORMALIZER = "unicode_nfkc_lowercase_ascii_whitespace_v1"
        private const val MAX_FEATURES = 30_000
        private const val PYTHON_WHITESPACE = "[\\u0009-\\u000D\\u001C-\\u0020\\u0085\\u00A0\\u1680" +
            "\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]"
        private val asciiWhitespace = Regex("[\\u0009-\\u000D\\u0020]+")
        private val consecutivePythonWhitespace = Regex("$PYTHON_WHITESPACE{2,}")

        internal fun normalize(text: String): String {
            val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            val trimmed = asciiWhitespace.replace(normalized, " ").trim(' ')
            // sklearn's character analyzer also collapses runs of 2+ Python Unicode whitespace characters.
            return consecutivePythonWhitespace.replace(trimmed, " ")
        }

        fun fromJson(json: String): PortableIntentClassifier {
            val root = JSONObject(json)
            require(root.getString("schema") == SCHEMA && root.getString("normalizer") == NORMALIZER)
            require(root.getInt("positive_label") == 1 && root.getString("norm") == "l2")
            require(root.getString("tf") == "natural log plus one")
            val size = root.getJSONObject("vocabulary").length()
            require(size in 1..MAX_FEATURES)
            val vocab = root.getJSONObject("vocabulary")
            val used = BooleanArray(size)
            val vocabulary = HashMap<String, Int>(size)
            val idfJson = root.getJSONArray("idf")
            val weightJson = root.getJSONArray("class_weights")
            val ngram = root.getJSONArray("ngram_range")
            require(idfJson.length() == size && weightJson.length() == size && ngram.length() == 2)
            val minN = ngram.getInt(0)
            val maxN = ngram.getInt(1)
            require(minN in 1..4 && maxN in minN..4)
            for (term in vocab.keys()) {
                val id = vocab.getInt(term)
                require(id in used.indices && !used[id] && term.codePointCount(0, term.length) in minN..maxN)
                used[id] = true
                vocabulary[term] = id
            }
            val idf = DoubleArray(size) { idfJson.getDouble(it).also { value ->
                require(value.isFinite() && value > 0.0)
            } }
            val weights = DoubleArray(size) { weightJson.getDouble(it).also { value -> require(value.isFinite()) } }
            val bias = root.getDouble("bias").also { require(it.isFinite()) }
            val threshold = root.getDouble("threshold").also { require(it.isFinite() && it in 0.0..1.0) }
            return PortableIntentClassifier(vocabulary, idf, weights, bias, minN, maxN, threshold)
        }
    }
}
