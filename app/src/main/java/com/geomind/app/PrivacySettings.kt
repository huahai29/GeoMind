package com.geomind.app

import android.content.Context

internal object PrivacySettings {
    private const val FILE = "geomind_privacy"
    private const val LOCK = "lock"
    private const val HIDE = "hide_reminders"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun locked(context: Context) = prefs(context).getBoolean(LOCK, false)
    fun setLock(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean(LOCK, enabled).apply()

    fun hidden(context: Context) = hideDetails(locked(context), prefs(context).getBoolean(HIDE, true))
    fun hideDetails(lockEnabled: Boolean, hidePreference: Boolean = true) = lockEnabled || hidePreference
    fun setHidden(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean(HIDE, enabled).apply()
}

internal data class ReminderText(val title: String, val body: String, val expanded: String = body) {
    companion object {
        fun alarm(hidden: Boolean, title: String, detail: String) =
            if (hidden) ReminderText("知途闹钟", "有事项提醒，请打开知途查看")
            else ReminderText("⏰ ${title.removePrefix("防漏提醒：")}", detail)

        fun detour(hidden: Boolean, place: String, tasks: List<com.geomind.app.data.entity.TaskEntity>, hint: String): ReminderText {
            if (hidden) return ReminderText("知途 · 顺路提醒", "有 ${tasks.size} 件顺路事项，打开知途查看")
            val lines = tasks.joinToString("\n") { task ->
                val extra = task.detail.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "• ${task.title}$extra"
            }
            return ReminderText("顺路提醒：$place 有 ${tasks.size} 件事可顺手办$hint",
                tasks.firstOrNull()?.let { "${it.title} ${it.detail}" }.orEmpty(), lines)
        }
    }
}
