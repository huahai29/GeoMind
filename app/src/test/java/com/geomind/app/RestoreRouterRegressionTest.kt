package com.geomind.app

import com.geomind.app.engine.HybridTaskParseRouter
import com.geomind.app.engine.ProposalAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RestoreRouterRegressionTest {
    @Test fun literalRestoreMessageIsNotRoutedToNewItemOrCloud() = runBlocking {
        val text = "天气预报有变化，比赛恢复正常举行，时间地点不变。"
        val result = HybridTaskParseRouter().parse(text, "手动粘贴", null, emptyList(), emptyList())
        assertEquals(1, result.proposals.size)
        val restored = result.proposals.single()
        assertEquals(ProposalAction.NEEDS_REVIEW, restored.action)
        assertEquals("L1_RESTORE_REVIEW", restored.routeLayer)
        assertNull(restored.targetTask)
        assertNull(restored.patch.title)
    }
}
