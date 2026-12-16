package com.geomind.app.viewmodel

import androidx.lifecycle.AndroidViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@dagger.hilt.android.lifecycle.HiltViewModel
internal class AppViewModel @javax.inject.Inject constructor(
    val session: ActivitySession
) : AndroidViewModel(session.application) {

    val tasks = session.tasks
    val places = session.places
    private val _toastMessage = session._toastMessage
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun formatTime(millis: Long?): String {
        if (millis == null) return "待核对"
        return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))
    }
}
