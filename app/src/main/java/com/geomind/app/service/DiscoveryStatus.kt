package com.geomind.app.service

import com.geomind.app.diagnostics.Step
import com.geomind.app.diagnostics.explanation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** In-memory counters only. A group summary often follows a child notification. */
internal data class DiscoveryStatus(val count: Int = 0, val lastIndividual: Step? = null) {
    fun received(step: Step) = DiscoveryStatus(count + 1, if (step == Step.GROUP_SUMMARY) lastIndividual else step)

    fun description(): String {
        val reason = lastIndividual?.let { "最近一条非汇总通知：" + it.explanation() } ?: "目前只收到汇总通知"
        return "本次监听收到 $count 次通知回调。$reason。"
    }
}

internal class DiscoveryTracker {
    private val current = MutableStateFlow<Map<String, DiscoveryStatus>>(emptyMap())
    val status = current.asStateFlow()

    fun record(appId: String, step: Step) {
        current.update { it + (appId to (it[appId] ?: DiscoveryStatus()).received(step)) }
    }

    fun retain(enabled: Set<String>) = current.update { map -> map.filterKeys { it in enabled } }
    fun clear() { current.value = emptyMap() }
}
