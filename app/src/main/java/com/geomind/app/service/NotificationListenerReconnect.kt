package com.geomind.app.service

import com.geomind.app.diagnostics.*
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Accessed under the capture store monitor, including from scheduled work. */
internal class NotificationListenerReconnect(
    private val monitor: Any,
    private val refreshAccess: (Context) -> Boolean,
    private val pruneRevoked: suspend (Context) -> Unit
) {
    // Android can destroy the listener without ending this process.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val throttle = RebindThrottle()
    private val disconnected = MutableStateFlow(false)
    val needsReconnect = disconnected.asStateFlow()
    private var owner: Any? = null
    private var automatic: Job? = null
    private val waiting = MutableStateFlow(false)
    val connecting = waiting.asStateFlow()

    private fun record(step: Step) = flowTrace.mark(flowTrace.begin(Entry.LISTENER), step)

    fun attach(instance: Any): Boolean {
        val replaced = owner != null && owner !== instance
        owner = instance
        record(Step.CONNECTED)
        resetRetries()
        return replaced
    }

    fun owns(instance: Any) = owner === instance

    fun detach(instance: Any): Boolean {
        if (!owns(instance)) return false
        owner = null
        record(Step.DISCONNECTED)
        return true
    }

    fun resetRetries() {
        automatic?.cancel()
        automatic = null
        waiting.value = false
        throttle.reset()
        disconnected.value = false
    }

    fun request(context: Context, manual: Boolean) {
        val granted = refreshAccess(context)
        if (!manual && automatic?.isActive == true) return
        val startedAt = SystemClock.elapsedRealtime()
        if (!throttle.request(startedAt, granted, owner != null, manual)) {
            if (manual) record(if (!granted) Step.NO_ACCESS else Step.REBIND_SKIPPED)
            return
        }
        automatic?.cancel()
        disconnected.value = false
        waiting.value = true
        record(if (manual) Step.REBIND_MANUAL else Step.REBIND_AUTO)
        requestRebind(context)
        automatic = scope.launch {
            for (wait in listOf(2_000L, 4_000L, 10_000L)) {
                delay(wait)
                synchronized(monitor) {
                    if (!isActive || owner != null || !canRetry(context)) return@launch
                    if (wait == 4_000L) {
                        waiting.value = false
                        disconnected.value = true
                        record(Step.REBIND_TIMEOUT)
                    } else {
                        record(Step.REBIND_RETRY)
                        requestRebind(context)
                    }
                }
            }
        }
    }

    fun retry(context: Context) {
        resetRetries()
        if (canRetry(context)) request(context, false)
    }

    private fun canRetry(context: Context): Boolean {
        if (refreshAccess(context)) return true
        scope.launch { pruneRevoked(context) }
        return false
    }

    private fun requestRebind(context: Context) {
        val component = ComponentName(context, GeoMindNotificationListener::class.java)
        runCatching { NotificationListenerService.requestRebind(component) }
            .onFailure { record(Step.REBIND_ERROR); Log.w("GeoMindNotification", "Rebind failed: ${it.javaClass.simpleName}") }
    }
}
