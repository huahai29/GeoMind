package com.geomind.app.service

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
    private var manualTimeout: Job? = null

    fun attach(instance: Any): Boolean {
        val replaced = owner != null && owner !== instance
        owner = instance
        resetRetries()
        return replaced
    }

    fun owns(instance: Any) = owner === instance

    fun detach(instance: Any): Boolean {
        if (!owns(instance)) return false
        owner = null
        return true
    }

    fun resetRetries() {
        automatic?.cancel()
        automatic = null
        manualTimeout?.cancel()
        manualTimeout = null
        throttle.reset()
        disconnected.value = false
    }

    fun request(context: Context, manual: Boolean) {
        val granted = refreshAccess(context)
        if (!manual && automatic?.isActive == true) return
        val startedAt = SystemClock.elapsedRealtime()
        if (!throttle.request(startedAt, granted, owner != null, manual)) return
        disconnected.value = false
        requestRebind(context)
        manualTimeout?.cancel()
        manualTimeout = scope.launch {
            delay(6_000)
            synchronized(monitor) {
                if (isActive && automatic?.isActive != true &&
                    throttle.stillWaiting(startedAt, refreshAccess(context), owner != null)) {
                    disconnected.value = true
                }
            }
        }
    }

    fun retry(context: Context) {
        resetRetries()
        automatic = scope.launch {
            if (!synchronized(monitor) { isActive && owner == null && canRetry(context) }) return@launch
            for (wait in listOf(1_000L, 4_000L, 12_000L)) {
                delay(wait)
                synchronized(monitor) {
                    if (!isActive || owner != null || !canRetry(context)) return@launch
                    requestRebind(context)
                }
            }
            delay(6_000)
            synchronized(monitor) {
                if (isActive && owner == null && canRetry(context)) disconnected.value = true
            }
        }
    }

    private fun canRetry(context: Context): Boolean {
        if (refreshAccess(context)) return true
        scope.launch { pruneRevoked(context) }
        return false
    }

    private fun requestRebind(context: Context) {
        val component = ComponentName(context, GeoMindNotificationListener::class.java)
        runCatching { NotificationListenerService.requestRebind(component) }
            .onFailure { Log.w("GeoMindNotification", "Rebind failed: ${it.javaClass.simpleName}") }
    }
}
