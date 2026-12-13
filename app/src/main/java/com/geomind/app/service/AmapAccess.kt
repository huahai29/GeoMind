package com.geomind.app.service

import android.content.Context
import android.util.Log
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer
import com.amap.api.services.core.ServiceSettings
import com.geomind.app.BuildConfig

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
    private val consent = AmapConsentState(
        configured = BuildConfig.AMAP_API_KEY.isNotBlank(),
        consented = prefs.getBoolean("consented", false)
    )
    val status = consent.status
    internal val revision get() = consent.revision
    internal fun beginRouteRequest() = consent.beginRouteRequest()
    internal fun acceptsRouteResult(requestRevision: Long) = consent.acceptsRouteResult(requestRevision)

    fun approve() {
        if (!consent.approve()) return
        prefs.edit().putBoolean("consented", true).apply()
    }

    fun revoke() {
        val previous = consent.revoke()
        if (previous == AmapStatus.UNCONFIGURED) return
        prefs.edit().remove("consented").apply()
        if (previous == AmapStatus.READY || previous == AmapStatus.FAILED) {
            runCatching { MapsInitializer.updatePrivacyAgree(appContext, false) }
            runCatching { ServiceSettings.updatePrivacyAgree(appContext, false) }
            runCatching { AMapLocationClient.updatePrivacyAgree(appContext, false) }
        }
    }

    fun initializeIfConsented(): Boolean = consent.initialize {
        runCatching {
            MapsInitializer.updatePrivacyShow(appContext, true, true)
            MapsInitializer.updatePrivacyAgree(appContext, true)
            ServiceSettings.updatePrivacyShow(appContext, true, true)
            ServiceSettings.updatePrivacyAgree(appContext, true)
            ServiceSettings.getInstance().setProtocol(ServiceSettings.HTTPS)
            AMapLocationClient.updatePrivacyShow(appContext, true, true)
            AMapLocationClient.updatePrivacyAgree(appContext, true)
        }.onFailure { Log.w("GeoMindMap", "SDK initialization failed: ${it.javaClass.simpleName}") }.isSuccess
    }
}
