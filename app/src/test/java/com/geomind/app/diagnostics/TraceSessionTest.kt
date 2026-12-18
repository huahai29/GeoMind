package com.geomind.app.diagnostics

import com.geomind.app.engine.HybridTaskParseRouter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TraceSessionTest {
    @Test fun credentialsAreHiddenEvenWhenSeparated() {
        for (hint in listOf("口令", "口 令", "动态码", "登录ＯＴＰ", "verification code", "password")) {
            assertFalse(Scrubber.clean("$hint abcXYZ").contains("abcXYZ"))
        }
    }

    @Test fun failedBatchDoesNotBecomeAnEmptyTrainingExample() {
        flowTrace.start()
        flowTrace.arm(true)
        finishImport(flowTrace.begin(Entry.SCREENSHOT), emptyList(), allOcrFailed = true) {
            error("failed batch must not be sampled")
        }
        assertEquals(Step.FAILED, flowTrace.events().last().step)
        assertTrue(flowTrace.panel.value.samples.isEmpty())
        finishImport(flowTrace.begin(Entry.SCREENSHOT), emptyList()) { "普通文本" }
        assertEquals(Step.NO_RESULT, flowTrace.events().last().step)
        assertEquals(1, flowTrace.panel.value.samples.size)
    }

    @After fun close() = flowTrace.clear()

    @Test fun offAndReleaseCannotRecordEvenIfArmed() {
        val release = TraceSession(supported = false)
        release.start(); release.arm(true); release.armPhoto(true)
        for (e in Entry.entries) assertNull(release.begin(e))
        assertNull(TraceSession().begin(Entry.PASTE))
    }
    @Test fun manualSamplesOnlyAndLimits() {
        val s = TraceSession(eventLimit = 5)
        s.start()
        assertTrue(s.panel.value.armed)
        assertFalse(s.panel.value.photoArmed)
        s.arm(false)
        s.offer(s.begin(Entry.PASTE), "no sample", "")
        s.arm(true)
        listOf(Entry.QQ, Entry.WECHAT, Entry.OTHER_SELECTED_APP, Entry.REFRESH, Entry.SHARED_IMAGE, Entry.SHARED_TEXT).forEach {
            s.offer(s.begin(it), "private fixture", "")
        }
        assertTrue(s.panel.value.samples.isEmpty())
        repeat(105) { s.offer(s.begin(Entry.PASTE), "报告", "0 条") }
        assertEquals(100,s.panel.value.samples.size)
        assertEquals(5,s.events().size)
        assertTrue(s.panel.value.evicted > 0)
        assertFalse(s.events().toString().contains("报告"))
    }
    @Test fun staleTokensCannotRestoreDeletedData() {
        val s = TraceSession()
        s.start(); s.arm(true); s.armPhoto(true)
        val old = s.begin(Entry.SCREENSHOT)
        s.arm(false); s.arm(true)
        s.offer(old,"old","old"); assertFalse(s.keepPhoto(old, Original(byteArrayOf(1),"image/png")))
        s.mark(old, Step.L1, 2); assertEquals(Step.L1, s.events().last().step)
        s.clear(); s.start()
        s.mark(old,Step.FAILED); assertTrue(s.events().isEmpty())
        assertTrue(s.panel.value.samples.isEmpty())
    }
    @Test fun photoOnlyForOneManualScreenshotAndSeparateFromSamples() {
        val s = TraceSession()
        s.start(); s.arm(true); s.armPhoto(true)
        assertFalse(s.begin(Entry.SHARED_IMAGE)!!.photo)
        val t = s.begin(Entry.SCREENSHOT)!!
        assertTrue(t.photo); assertFalse(s.begin(Entry.SCREENSHOT)!!.photo)
        assertFalse(s.keepPhoto(t, Original(ByteArray(MAX_ORIGINAL + 1),"image/png")))
        assertTrue(s.keepPhoto(t, Original(byteArrayOf(3),"image/png")))
        s.stop(); assertEquals(1,s.panel.value.photos.size)
        s.deletePhoto(t.id); assertNull(s.photo(t.id))
    }
    @Test fun maskFieldsAndDoNotMaskOrdinaryClocks() {
        val s = TraceSession()
        s.start(); s.arm(true); val t = s.begin(Entry.PASTE)!!
        s.offer(t, "验证码６２３４５６", "Bearer abcsecretXYZ")
        val row = s.panel.value.samples.single()
        assertFalse(row.input.contains("623456"))
        assertFalse(row.output.contains("abcsecretXYZ"))
        s.edit(t.id); s.save(t.id,"联系138 1234 5678 取件码3-2-584","网页https://test.invalid/private","发给fake@example.net")
        with(s.panel.value.samples.single()) {
            assertFalse(input.contains("5678")); assertFalse(input.contains("584"))
            assertFalse(output.contains("test.invalid")); assertFalse(correction.contains("@"))
        }
        assertEquals("12-17 14:00", Scrubber.clean("12-17 14:00"))
        s.delete(t.id); assertTrue(s.panel.value.samples.isEmpty())
    }
    @Test fun realLocalRouterProbeDoesNotChangeOutputsAndKeepsZero() = runBlocking {
        val router = HybridTaskParseRouter()
        for (text in listOf("哈哈哈", "您的快递已到东门驿站，请凭取件码3-2-584领取")) {
            val control = router.parse(text,"粘贴",null,emptyList(),emptyList())
            val stages = mutableListOf<Step>()
            val observed = router.parseTraced(text,"粘贴",null,emptyList(),emptyList(),
                probe = { stage, _ -> stages += stage })
            assertEquals(control.routeLayer, observed.routeLayer)
            assertEquals(control.proposals.map { it.patch }, observed.proposals.map { it.patch })
            assertEquals(control.proposals.map { it.action }, observed.proposals.map { it.action })
            assertTrue(stages.isNotEmpty())
            if (text == "哈哈哈") assertTrue(observed.proposals.isEmpty())
        }
    }
}
