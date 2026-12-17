package com.geomind.app.performance

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import com.geomind.app.BuildConfig
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SampleStore(context: Context, name: String = "performance.db") :
    SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE samples (id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
        db.execSQL("""CREATE TRIGGER trim_samples AFTER INSERT ON samples
            BEGIN DELETE FROM samples WHERE id <= NEW.id - 10000; END""")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    fun append(sample: Sample) {
        writableDatabase.execSQL("INSERT INTO samples(payload) VALUES (?)", arrayOf(sample.json().toString()))
    }
    fun snapshot(): List<Sample> = readableDatabase.rawQuery("SELECT payload FROM samples ORDER BY id", null).use {
        buildList { while (it.moveToNext()) add(Sample.decode(it.getString(0))) }
    }
    fun clear() = writableDatabase.execSQL("DELETE FROM samples")
}

internal object Diagnostics {
    private val active = MutableStateFlow(false)
    val enabled = active.asStateFlow()
    private val errors = MutableStateFlow(0)
    val dropped = errors.asStateFlow()
    val build = "${BuildConfig.VERSION_NAME}/${BuildConfig.BUILD_TYPE}/${BuildConfig.DIAGNOSTIC_REVISION}"
    private lateinit var app: Context
    private val store by lazy { SampleStore(app) }
    private val prefs get() = app.getSharedPreferences("performance", Context.MODE_PRIVATE)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial by lazy { Dispatchers.IO.limitedParallelism(1) }
    private val scope by lazy { CoroutineScope(SupervisorJob() + serial) }
    private val pending = AtomicInteger()
    @Volatile private var generation = 0L

    fun init(context: Context) {
        app = context.applicationContext
        if (!BuildConfig.ENABLE_DIAGNOSTICS) {
            prefs.edit().remove("enabled").apply()
            return
        }
        active.value = prefs.getBoolean("enabled", false)
    }

    fun setEnabled(value: Boolean) {
        if (!BuildConfig.ENABLE_DIAGNOSTICS) return
        if (!value) active.value = false
        generation++
        prefs.edit().putBoolean("enabled", value).apply()
        active.value = value
    }

    fun record(metric: Metric, value: Long = 1L, outcome: Outcome = Outcome.OK,
               failure: Failure = Failure.NONE, token: Long = generation) {
        if (!active.value || token != generation) return
        if (pending.incrementAndGet() > 256) {
            pending.decrementAndGet()
            errors.value++
            return
        }
        val time = System.currentTimeMillis()
        scope.launch {
            try {
                if (token >= clearedBefore) {
                    store.append(Sample(time, metric, value, outcome, failure, build,
                        Build.MODEL.take(80), Build.VERSION.SDK_INT))
                }
            } catch (_: Exception) {
                errors.value++
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    private var clearedBefore = 0L
    suspend fun clear() {
        if (!BuildConfig.ENABLE_DIAGNOSTICS) {
            withContext(Dispatchers.IO) {
                if (app.getDatabasePath("performance.db").exists()) check(app.deleteDatabase("performance.db"))
            }
            return
        }
        setEnabled(false)
        val boundary = generation
        withContext(serial) {
            clearedBefore = boundary
            store.clear()
            errors.value = 0
        }
    }

    suspend fun rows() = withContext(serial) { store.snapshot() }

    suspend fun export(uri: Uri, csv: Boolean) {
        val snapshot = rows()
        withContext(Dispatchers.IO) {
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                writeReport(it, snapshot, csv)
            }
        }
    }

    inline fun <T> measure(metric: Metric, result: (T) -> Outcome = { Outcome.OK }, block: () -> T): T {
        val token = generation
        if (!active.value) return block()
        val start = System.nanoTime()
        var outcome = Outcome.FAILED
        var failure = Failure.NONE
        try {
            val value = block()
            outcome = result(value)
            return value
        } catch (e: Exception) {
            if (e is CancellationException) outcome = Outcome.CANCELLED
            else failure = when (e) {
                is java.net.SocketTimeoutException -> Failure.TIMEOUT
                is java.io.IOException -> Failure.IO
                is SecurityException -> Failure.SECURITY
                else -> Failure.OTHER
            }
            throw e
        } finally {
            record(metric, (System.nanoTime() - start) / 1_000, outcome, failure, token)
        }
    }
}
