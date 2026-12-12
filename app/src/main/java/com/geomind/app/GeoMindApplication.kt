package com.geomind.app

import android.app.Application
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.service.AmapAccess
import com.geomind.app.service.TaskReminderScheduler

class GeoMindApplication : Application() {

    val database: GeoMindDatabase by lazy { GeoMindDatabase.getInstance(this) }
    val amapAccess by lazy { AmapAccess(this) }

    override fun onCreate() {
        super.onCreate()
        TaskReminderScheduler.ensureChannels(this)

    }
}
