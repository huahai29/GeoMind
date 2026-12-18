package com.geomind.app.diagnostics

import com.geomind.app.engine.LocalIntentPasteExperiment
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.PortableIntentClassifier
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PreviewTraceTest {
    @Test fun sameInputOffOnUsesRealFrozenModelAndKeepsResultsSeparate() {
        val model = "src/debug/assets/${PortableIntentClassifier.ASSET_PATH}"
        val runner = LocalIntentPasteExperiment(LocalTaskParser()) {
            listOf(File(model),File("app",model)).first { it.isFile }.readText()
        }
        val input = "【菜鸟驿站】您的包裹已到东门菜鸟驿站，取件码3-5-728\n宿舍快没电了，记得明天充五十块"
        val session = TraceSession()
        session.start()
        val off = session.begin(Entry.PREVIEW_OFF)!!
        val a = runner.run(input,"测试粘贴",null,emptyList(),emptyList(),false)
        tracePreview(off,input,a,session)
        val on = session.begin(Entry.PREVIEW_ON)!!
        val b = runner.run(input,"测试粘贴",null,emptyList(),emptyList(),true)
        tracePreview(on,input,b,session)
        assertEquals(a.localCount,b.localCount)
        assertEquals(1,b.hintCount)
        assertTrue(session.events().filter { it.id == off.id }.none { it.step == Step.AB_HINTS })
        val ev = session.events().filter { it.id == on.id }
        assertEquals(1,ev.single { it.step == Step.AB_HINTS }.count)
        assertEquals(528514,ev.single { it.step == Step.AB_THRESHOLD_PPM }.count)
        val metadata = DiagnosticExports.payload(session,null,35)
        assertFalse(metadata.toString().contains("东门")); assertFalse(metadata.has("samples"))
        val samples = DiagnosticExports.payload(session,setOf(on.id),35)
        assertFalse(samples.has("events")); assertFalse(samples.toString().contains("3-5-728"))
        val selected = samples.getJSONArray("samples")
        assertEquals(1,selected.length()); assertEquals("PREVIEW_ON",selected.getJSONObject(0).getString("source"))
        assertFalse(samples.toString().contains(off.id.toString()))
        assertTrue(samples.toString().contains("ASSIST_SCORE"))
        val combined = DiagnosticExports.payload(session,setOf(on.id),35,true)
        assertEquals(1, combined.getJSONArray("samples").length())
        assertEquals(session.events().size, combined.getJSONArray("events").length())
        assertFalse(combined.toString().contains("3-5-728"))
    }
    @Test fun enabledProbeWithoutSampleModeDoesNotKeepTextOrOriginals() {
        val session = TraceSession()
        session.start(); session.arm(false)
        val result = LocalIntentPasteExperiment.Preview(modelStatus = LocalIntentPasteExperiment.Status.MODEL_UNAVAILABLE)
        tracePreview(session.begin(Entry.PREVIEW_ON),"private fixture",result,session)
        assertTrue(session.panel.value.samples.isEmpty()); assertTrue(session.panel.value.photos.isEmpty())
        assertTrue(session.events().any { it.step == Step.AB_UNAVAILABLE })
        assertFalse(DiagnosticExports.payload(session,null,35).toString().contains("private fixture"))
    }
}
