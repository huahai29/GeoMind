package com.geomind.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geomind.app.GeoMindApplication
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AppViewModel(application: Application) : AndroidViewModel(application) {
    val session = ActivitySession(application as GeoMindApplication, viewModelScope)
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
