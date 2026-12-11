package com.geomind.app

import android.app.Application
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer
import com.amap.api.services.core.ServiceSettings
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.service.TaskReminderScheduler

class GeoMindApplication : Application() {

    val database: GeoMindDatabase by lazy { GeoMindDatabase.getInstance(this) }

    override fun onCreate() {
        super.onCreate()
        TaskReminderScheduler.ensureChannels(this)

        // 高德 SDK 隐私合规声明（必须在任何 MapView / AMapLocationClient / RouteSearch 初始化前调用）
        runCatching {
            MapsInitializer.updatePrivacyShow(this, true, true)
            MapsInitializer.updatePrivacyAgree(this, true)
            AMapLocationClient.updatePrivacyShow(this, true, true)
            AMapLocationClient.updatePrivacyAgree(this, true)
            ServiceSettings.updatePrivacyShow(this, true, true)
            ServiceSettings.updatePrivacyAgree(this, true)
        }
    }
}
