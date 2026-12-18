package com.geomind.app.service

import android.content.Context
import com.geomind.app.BuildConfig
import com.geomind.app.engine.PortableIntentClassifier

internal object LocalAssistSettings {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("local_assist", Context.MODE_PRIVATE)
    const val MODEL = "model"
    const val REFERENCE = "paste_reference"
    @Volatile private var cached: PortableIntentClassifier? = null
    fun model(ctx: Context): PortableIntentClassifier? {
        if (!BuildConfig.DEBUG || !prefs(ctx).getBoolean(MODEL, true)) return null
        return cached ?: synchronized(this) {
            cached ?: runCatching {
                ctx.assets.open(PortableIntentClassifier.ASSET_PATH).bufferedReader().use {
                    PortableIntentClassifier.fromJson(it.readText())
                }
            }.getOrNull()?.also { cached = it }
        }
    }
}
