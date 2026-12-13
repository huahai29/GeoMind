package com.geomind.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AmapConsentState(configured: Boolean, consented: Boolean) {
    private val _status = MutableStateFlow(when {
        !configured -> AmapStatus.UNCONFIGURED
        consented -> AmapStatus.CONSENTED
        else -> AmapStatus.NEEDS_CONSENT
    })
    val status = _status.asStateFlow()

    @Volatile
    var revision = 0L
        private set

    fun approve(): Boolean {
        if (status.value == AmapStatus.UNCONFIGURED || status.value == AmapStatus.READY) return false
        _status.value = AmapStatus.CONSENTED
        return true
    }

    fun revoke(): AmapStatus {
        val previous = status.value
        if (previous != AmapStatus.UNCONFIGURED) {
            // 重新授权会再次进入 READY，所以仅检查 READY 不能拦截旧回调。
            revision++
            _status.value = AmapStatus.NEEDS_CONSENT
        }
        return previous
    }

    fun initialize(startSdk: () -> Boolean): Boolean {
        if (status.value == AmapStatus.READY) return true
        if (status.value != AmapStatus.CONSENTED) return false
        val ready = startSdk()
        _status.value = if (ready) AmapStatus.READY else AmapStatus.FAILED
        return ready
    }

    fun beginRouteRequest(): Long? = revision.takeIf { status.value == AmapStatus.READY }

    fun acceptsRouteResult(requestRevision: Long): Boolean =
        requestRevision == revision && status.value == AmapStatus.READY
}
