package com.geomind.app

import com.geomind.app.engine.LocalIntentPasteExperiment
import com.geomind.app.engine.LocalIntentPasteExperiment.Status
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.PortableIntentClassifier
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException

class LocalIntentPasteExperimentTest {
    private val positive = "宿舍快没电了，记得明天充五十块"
    private val negative = "我上周就把报告交好了"
    private val pickup = "【菜鸟驿站】您的包裹已到东门菜鸟驿站，取件码3-5-728"
    private val modelJson by lazy {
        val name = "src/debug/assets/${PortableIntentClassifier.ASSET_PATH}"
        listOf(File(name), File("app", name)).first { it.isFile }.readText()
    }

    @Test fun frozenScoresMatchPythonAcrossUnicodeAndOov() {
        val reader = checkNotNull(javaClass.getResourceAsStream("/intent-experiment/portable-golden.json"))
        val cases = reader.bufferedReader().use { JSONArray(it.readText()) }
        val model = PortableIntentClassifier.fromJson(modelJson)
        assertEquals(0.528513781208552, model.threshold, 1e-12)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val text = c.getString("text")
            val actual = model.score(text)
            if (c.isNull("intent_score")) assertNull(text, actual)
            else {
                requireNotNull(actual)
                assertEquals(text, c.getDouble("intent_score"), actual.value, 1e-10)
                assertEquals(text, c.getBoolean("candidate"), actual.isCandidate)
            }
        }
    }

    @Test fun disabledUsesSameL1WithoutLoadingModelAndEnabledShowsUncoveredHint() {
        val parser = LocalTaskParser()
        var loads = 0
        val runner = LocalIntentPasteExperiment(parser) { loads++; modelJson }
        val text = "$pickup\n$positive"
        val l1 = parser.parsePastedText(text, "测试粘贴", null, emptyList(), emptyList())
        val a = runner.run(text, "测试粘贴", null, emptyList(), emptyList(), false)
        assertEquals(Status.OFF, a.modelStatus)
        assertEquals(0, loads)
        assertEquals(l1.size, a.localCount)
        assertTrue(a.localCount > 0)
        val b = runner.run(text, "测试粘贴", null, emptyList(), emptyList(), true)
        assertEquals(Status.SCORED, b.modelStatus)
        assertEquals(a.localCount, b.localCount)
        assertEquals(a.localTitles, b.localTitles)
        assertEquals(1, b.scoredCount)
        assertEquals(1, b.hintCount)
        assertEquals(positive, b.hints.single().maskedText)
        assertEquals(1, loads)
        val second = runner.run(negative, "测试粘贴", null, emptyList(), emptyList(), true)
        assertEquals(0, second.hintCount)
        assertEquals(1, loads)
    }

    @Test fun credentialDoesNotLoadOrReachClassifier() {
        val runner = LocalIntentPasteExperiment(LocalTaskParser()) { error("no model read expected") }
        for (text in listOf("登录验证码804211，五分钟内有效。", "登录ＯＴＰ 731002。", "口令 abcXYZ", "动态码 abcXYZ", "verification code abcXYZ")) {
            val result = runner.run(text, "测试粘贴", null, emptyList(), emptyList(), true)
            assertEquals(Status.NO_FRAGMENTS, result.modelStatus)
            assertEquals(1, result.skippedSensitive)
            assertTrue(result.hints.isEmpty())
        }
    }

    @Test fun missingOrInvalidAssetDoesNotDiscardL1() {
        val parser = LocalTaskParser()
        val missing = LocalIntentPasteExperiment(parser) { throw FileNotFoundException() }
        val invalid = LocalIntentPasteExperiment(parser) { "not JSON" }
        val text = "$pickup\n$positive"
        val before = parser.parsePastedText(text, "测试粘贴", null, emptyList(), emptyList())
        assertTrue(before.isNotEmpty())
        for (runner in listOf(missing, invalid)) {
            val result = runner.run(text, "测试粘贴", null, emptyList(), emptyList(), true)
            assertEquals(Status.MODEL_UNAVAILABLE, result.modelStatus)
            assertEquals(before.size, result.localCount)
            assertEquals(0, result.hintCount)
        }
    }

    @Test fun noFeaturesAndTooLongNeverBecomeCandidate() {
        val runner = LocalIntentPasteExperiment(LocalTaskParser()) { modelJson }
        val noWords = runner.run("🧊🛼", "测试粘贴", null, emptyList(), emptyList(), true)
        assertEquals(0, noWords.hintCount)
        assertEquals(0, noWords.scoredCount)
        assertEquals(1, noWords.noFeaturesCount)
        val huge = runner.run("哈".repeat(8_001), "测试粘贴", null, emptyList(), emptyList(), true)
        assertEquals(Status.TOO_LONG, huge.modelStatus)
    }
}
