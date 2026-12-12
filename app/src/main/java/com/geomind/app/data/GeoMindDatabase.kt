package com.geomind.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.withTransaction
import com.geomind.app.data.dao.CaptureLogDao
import com.geomind.app.data.dao.PlaceDao
import com.geomind.app.data.dao.TaskDao
import com.geomind.app.data.dao.TaskRevisionDao
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.GeoMindConverters
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity

@Database(
    entities = [
        TaskEntity::class,
        TaskRevisionEntity::class,
        PlaceEntity::class,
        CaptureLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(GeoMindConverters::class)
abstract class GeoMindDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun taskRevisionDao(): TaskRevisionDao
    abstract fun placeDao(): PlaceDao
    abstract fun captureLogDao(): CaptureLogDao

    suspend fun saveTaskWithRevision(task: TaskEntity, revision: TaskRevisionEntity) = withTransaction {
        taskDao().update(task)
        taskRevisionDao().insert(revision)
    }

    companion object {
        @Volatile
        private var INSTANCE: GeoMindDatabase? = null

        fun getInstance(context: Context): GeoMindDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GeoMindDatabase::class.java,
                    "geomind_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
