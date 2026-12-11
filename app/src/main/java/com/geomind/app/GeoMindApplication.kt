package com.geomind.app

import android.app.Application
import com.amap.api.maps.MapsInitializer
import com.amap.api.services.core.ServiceSettings
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.service.TaskReminderScheduler

class GeoMindApplication : Application() {

    val database: GeoMindDatabase by lazy { GeoMindDatabase.getInstance(this) }

    override fun onCreate() {
        super.onCreate()
        TaskReminderScheduler.ensureChannels(this)

        // 高德 SDK 隐私合规声明：拆分为独立 runCatching，防止某个模块类缺失时中断后续初始化
        runCatching {
            MapsInitializer.updatePrivacyShow(this, true, true)
            MapsInitializer.updatePrivacyAgree(this, true)
        }
        runCatching {
            ServiceSettings.updatePrivacyShow(this, true, true)
            ServiceSettings.updatePrivacyAgree(this, true)
            ServiceSettings.getInstance().setProtocol(ServiceSettings.HTTPS)
        }
        runCatching {
            val clazz = Class.forName("com.amap.api.location.AMapLocationClient")
            clazz.getMethod("updatePrivacyShow", android.content.Context::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(null, this, true, true)
            clazz.getMethod("updatePrivacyAgree", android.content.Context::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, this, true)
        }
    }
}
