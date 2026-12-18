package com.geomind.app

import com.geomind.app.diagnostics.Step
import com.geomind.app.service.DiscoveryStatus
import org.junit.Assert.*
import org.junit.Test

class DiscoveryStatusTest {
    @Test fun summariesDoNotHideTheLastIndividualFailure() {
        val first = DiscoveryStatus().received(Step.GROUP_SUMMARY)
        assertNull(first.lastIndividual)
        val rejected = first.received(Step.NOT_CONVERSATION).received(Step.GROUP_SUMMARY)
        assertEquals(3, rejected.count)
        assertEquals(Step.NOT_CONVERSATION, rejected.lastIndividual)
        assertEquals(Step.VERIFIED_KEY, rejected.received(Step.VERIFIED_KEY).lastIndividual)
    }
}
