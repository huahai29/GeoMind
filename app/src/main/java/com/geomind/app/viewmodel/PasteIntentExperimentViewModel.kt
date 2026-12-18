package com.geomind.app.viewmodel

import com.geomind.app.diagnostics.*
import com.geomind.app.BuildConfig
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.domain.PreviewPasteIntentUseCase
import com.geomind.app.engine.LocalIntentPasteExperiment
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
internal class PasteIntentExperimentViewModel @Inject constructor(
    private val preview: PreviewPasteIntentUseCase
) : ViewModel() {
    data class State(
        val enabled: Boolean = false,
        val loading: Boolean = false,
        val result: LocalIntentPasteExperiment.Preview? = null,
        val failed: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()

    private var pending: Job? = null
    private var revision = 0L

    fun toggle(enabled: Boolean) {
        if (!BuildConfig.DEBUG || !BuildConfig.ENABLE_DIAGNOSTICS) return
        cancelCurrent()
        _state.value = State(enabled = enabled)
    }

    fun inputChanged() = toggle(_state.value.enabled)

    fun close() = toggle(false)

    fun run(text: String, source: String, sentAt: Long?) {
        if (!BuildConfig.DEBUG || !BuildConfig.ENABLE_DIAGNOSTICS || text.isBlank()) return
        cancelCurrent()
        val request = revision
        val enabled = _state.value.enabled
        val trace = flowTrace.begin(if (enabled) Entry.PREVIEW_ON else Entry.PREVIEW_OFF)
        _state.value = State(enabled = enabled, loading = true)
        pending = viewModelScope.launch {
            try {
                val result = preview(text, source, sentAt, enabled)
                if (request == revision) {
                    tracePreview(trace, text, result)
                    _state.value = State(enabled = enabled, result = result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                flowTrace.mark(trace, Step.FAILED)
                if (trace?.sample == true) flowTrace.offer(trace, text, "试跑失败")
                // The paste form and the normal parse button remain available for retry.
                if (request == revision) _state.value = State(enabled = enabled, failed = true)
            }
        }
        pending?.invokeOnCompletion { if (it is CancellationException) flowTrace.mark(trace, Step.CANCELLED) }
    }

    private fun cancelCurrent() {
        revision++
        pending?.cancel()
        pending = null
    }
}
