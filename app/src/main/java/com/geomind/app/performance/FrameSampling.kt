package com.geomind.app.performance

import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal fun ComponentActivity.trackPerformance(created: Long) {
    val view = window.decorView
    if (Diagnostics.enabled.value) {
        val listener = object : ViewTreeObserver.OnDrawListener {
            var drawn = false
            override fun onDraw() {
                if (drawn) return
                drawn = true
                Diagnostics.record(Metric.FIRST_DRAW, (System.nanoTime() - created) / 1_000_000)
                view.post { if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnDrawListener(this) }
            }
        }
        view.viewTreeObserver.addOnDrawListener(listener)
    }
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) {
            Diagnostics.enabled.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                var frames = 0
                val listener = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
                    if (++frames % 60 == 0) {
                        val duration = frame.getMetric(FrameMetrics.TOTAL_DURATION)
                        if (duration >= 0) Diagnostics.record(Metric.FRAME, duration / 1_000)
                    }
                }
                window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
                try {
                    while (true) {
                        val runtime = Runtime.getRuntime()
                        Diagnostics.record(Metric.HEAP, (runtime.totalMemory() - runtime.freeMemory()) / 1024)
                        kotlinx.coroutines.delay(30_000)
                    }
                } finally {
                    window.removeOnFrameMetricsAvailableListener(listener)
                }
            }
        }
    }
}
