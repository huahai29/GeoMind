package com.geomind.app.service

import com.geomind.app.diagnostics.*
import android.content.ComponentName
import android.content.Context
import android.os.Build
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
    private val attempts = MutableStateFlow(0)
    val attempt = attempts.asStateFlow()
    private var first = true
    private var started: Long? = null
    private var lastBindingReset: Long? = null
    private var owner: Any? = null
    private var automatic: Job? = null
    private val waiting = MutableStateFlow(false)
    val connecting = waiting.asStateFlow()

    private fun record(step: Step) = flowTrace.mark(flowTrace.begin(Entry.LISTENER), step)

    fun attach(instance: Any): Boolean {
        val replaced = owner != null && owner !== instance
        owner = instance
        started?.let { flowTrace.mark(flowTrace.begin(Entry.LISTENER), Step.RECOVERY_MS,
            (SystemClock.elapsedRealtime() - it).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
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

    fun revoke() {
        owner = null
        resetRetries()
    }

    fun resetRetries() {
        started = null
        attempts.value = 0
        automatic?.cancel()
        automatic = null
        waiting.value = false
        throttle.reset()
        disconnected.value = false
    }

    fun request(context: Context, manual: Boolean, foreground: Boolean = false) {
        if (foreground) {
            record(if (first) Step.COLD_START else Step.FOREGROUND)
            first = false
        }
        val granted = refreshAccess(context)
        flowTrace.mark(flowTrace.begin(Entry.LISTENER), Step.ACCESS, if (granted) 1 else 0)
        if (!NotificationCaptureStore.config.value.masterListenEnabled) {
            resetRetries()
            record(Step.MASTER_OFF)
            return
        }
        if (!manual && automatic?.isActive == true) { record(Step.BUSY); return }
        if (foreground) throttle.foreground()
        val startedAt = SystemClock.elapsedRealtime()
        if (!throttle.request(startedAt, granted, owner != null, manual)) {
            record(if (!granted) Step.NO_ACCESS else if (owner != null) Step.CONNECTED else Step.COOLDOWN)
            return
        }
        if (manual && automatic?.isActive == true) {
            record(Step.REBIND_MANUAL)
            requestRebind(context)
            return
        }
        val restartOnRequest = manual && disconnected.value
        started = startedAt
        attempts.value = 1
        disconnected.value = false
        waiting.value = true
        record(if (manual) Step.REBIND_MANUAL else Step.REBIND_AUTO)
        requestRebind(context, restart = restartOnRequest)
        automatic = scope.launch {
            for ((index, wait) in recoveryDelays.withIndex()) {
                delay(wait)
                synchronized(monitor) {
                    if (!recoveryAllowed(isActive, owner != null, NotificationCaptureStore.config.value.masterListenEnabled) ||
                        !canRetry(context)) return@launch
                    if (index == recoveryDelays.lastIndex) {
                        waiting.value = false
                        disconnected.value = true
                        record(Step.REBIND_TIMEOUT)
                    } else {
                        attempts.value++
                        record(Step.REBIND_RETRY)
                        requestRebind(context, restart = index == 1)
                    }
                }
            }
        }
    }

    fun onEnabled(context: Context) {
        if (automatic?.isActive != true) throttle.foreground()
        request(context, false)
    }

    fun retry(context: Context) {
        resetRetries()
        if (canRetry(context)) request(context, false)
    }

    private fun canRetry(context: Context): Boolean {
        if (!NotificationCaptureStore.config.value.masterListenEnabled) return false
        if (refreshAccess(context)) return true
        scope.launch { pruneRevoked(context) }
        return false
    }

    private fun requestRebind(context: Context, restart: Boolean = false) {
        val component = ComponentName(context, GeoMindNotificationListener::class.java)
        val now = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            restart && shouldResetBinding(now, lastBindingReset)) {
            lastBindingReset = now
            runCatching { NotificationListenerService.requestUnbind(component) }
                .onSuccess { record(Step.BINDING_RESET) }
                .onFailure { record(Step.BINDING_RESET_FAILED) }
        }
        runCatching { NotificationListenerService.requestRebind(component) }
            .onFailure { record(Step.REBIND_ERROR); Log.w("GeoMindNotification", "Rebind failed: ${it.javaClass.simpleName}") }
    }
}

internal val recoveryDelays = listOf(2_000L, 4_000L, 9_000L)
internal fun recoveryAllowed(active: Boolean, connected: Boolean, enabled: Boolean) =
    active && !connected && enabled

/** Keep delayed callbacks and repeated foreground visits from cycling the service. */
internal fun shouldResetBinding(now: Long, lastReset: Long?): Boolean =
    lastReset == null || now - lastReset >= 15_000L
