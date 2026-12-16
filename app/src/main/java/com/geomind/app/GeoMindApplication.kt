package com.geomind.app

import android.app.Application
import android.util.Log
import com.geomind.app.data.GeoMindDatabase
import com.geomind.app.service.AmapAccess
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@dagger.hilt.android.HiltAndroidApp
class GeoMindApplication : Application() {

    val database: GeoMindDatabase by lazy { GeoMindDatabase.getInstance(this) }
    val amapAccess by lazy { AmapAccess(this) }

    override fun onCreate() {
        super.onCreate()
        TaskReminderScheduler.ensureChannels(this)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TaskReminderScheduler.rescheduleAllActiveReminders(this@GeoMindApplication)
                com.geomind.app.service.AlarmJournal.checkMissed(this@GeoMindApplication)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.e("GeoMindAlarm", "Unable to recover pending reminders at startup", e)
            }
        }
    }
}
