package com.geomind.app.service

import android.content.Context
import android.util.Log
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer
import com.amap.api.services.core.ServiceSettings
import com.geomind.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AmapStatus(val message: String) {
    UNCONFIGURED("当前安装包未配置高德底图，可查看文字路线和直线估算。"),
    NEEDS_CONSENT("高德服务未授权，可查看文字路线和直线估算。"),
    CONSENTED("正在准备高德服务。"),
    READY(""),
    FAILED("高德服务初始化失败，可重试或继续查看文字路线。")
}

class AmapAccess(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("geomind_amap_consent", Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(
        when {
            BuildConfig.AMAP_API_KEY.isBlank() -> AmapStatus.UNCONFIGURED
            prefs.getBoolean("consented", false) -> AmapStatus.CONSENTED
            else -> AmapStatus.NEEDS_CONSENT
        }
    )
    val status = _status.asStateFlow()

    fun approve() {
        if (_status.value == AmapStatus.UNCONFIGURED || _status.value == AmapStatus.READY) return
        prefs.edit().putBoolean("consented", true).apply()
        _status.value = AmapStatus.CONSENTED
    }

    fun revoke() {
        val previous = _status.value
        if (previous == AmapStatus.UNCONFIGURED) return
        _status.value = AmapStatus.NEEDS_CONSENT
        prefs.edit().remove("consented").apply()
        if (previous == AmapStatus.READY || previous == AmapStatus.FAILED) {
            runCatching { MapsInitializer.updatePrivacyAgree(appContext, false) }
            runCatching { ServiceSettings.updatePrivacyAgree(appContext, false) }
            runCatching { AMapLocationClient.updatePrivacyAgree(appContext, false) }
        }
    }

    fun initializeIfConsented(): Boolean {
        if (_status.value == AmapStatus.READY) return true
        if (_status.value != AmapStatus.CONSENTED) return false
        val ready = runCatching {
            MapsInitializer.updatePrivacyShow(appContext, true, true)
            MapsInitializer.updatePrivacyAgree(appContext, true)
            ServiceSettings.updatePrivacyShow(appContext, true, true)
            ServiceSettings.updatePrivacyAgree(appContext, true)
            ServiceSettings.getInstance().setProtocol(ServiceSettings.HTTPS)
            AMapLocationClient.updatePrivacyShow(appContext, true, true)
            AMapLocationClient.updatePrivacyAgree(appContext, true)
        }.onFailure { Log.w("GeoMindMap", "SDK initialization failed: ${it.javaClass.simpleName}") }.isSuccess
        _status.value = if (ready) AmapStatus.READY else AmapStatus.FAILED
        return ready
    }
}
