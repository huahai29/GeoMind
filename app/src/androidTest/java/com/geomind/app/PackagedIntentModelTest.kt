package com.geomind.app

import androidx.test.platform.app.InstrumentationRegistry
import com.geomind.app.engine.PortableIntentClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackagedIntentModelTest {
    @Test fun debugApkScoresElectricityNoticeLikeFrozenPythonModel() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val model = assets.open(PortableIntentClassifier.ASSET_PATH)
            .bufferedReader(Charsets.UTF_8).use { PortableIntentClassifier.fromJson(it.readText()) }
        val score = checkNotNull(model.score("宿舍快没电了，记得明天充五十块"))
        // Frozen v0.1 reference from intent-experiment/portable-golden.json.
        assertEquals(0.528513781208552, model.threshold, 1e-12)
        assertEquals(0.6406153862184634, score.value, 1e-10)
        assertTrue(score.isCandidate)
    }
}
