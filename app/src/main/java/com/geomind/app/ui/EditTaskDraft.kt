package com.geomind.app.ui

import android.os.Bundle
import com.geomind.app.data.entity.TaskEntity

internal data class EditTaskFields(
    val title: String, val detail: String, val place: String, val placeId: Long?, val reminder: Long?, val deadline: Long? = null
) {
    constructor(task: TaskEntity) : this(
        task.title, task.detail, task.placeKeyword.orEmpty(), task.placeId, task.remindAtMillis, task.deadlineMillis
    )

    fun pack(): Bundle = Bundle().apply {
        putString("title", title)
        putString("detail", detail)
        putString("place", place)
        placeId?.let { putLong("placeId", it) }
        deadline?.let { putLong("deadline", it) }
        reminder?.let { putLong("reminder", it) }
    }

    companion object {
        fun unpack(bundle: Bundle) = EditTaskFields(
            bundle.getString("title").orEmpty(), bundle.getString("detail").orEmpty(),
            bundle.getString("place").orEmpty(),
            bundle.getLong("placeId").takeIf { bundle.containsKey("placeId") },
            bundle.getLong("reminder").takeIf { bundle.containsKey("reminder") },
            bundle.getLong("deadline").takeIf { bundle.containsKey("deadline") }
        )
    }
}

internal data class EditTaskDraft(
    val baseVersion: Int, val base: EditTaskFields, val current: EditTaskFields = base, val conflict: Boolean = false
) {
    constructor(task: TaskEntity) : this(task.version, EditTaskFields(task))

    fun needsRebase(task: TaskEntity): Boolean = baseVersion != task.version || base != EditTaskFields(task)

    fun rebase(task: TaskEntity): EditTaskDraft {
        if (!needsRebase(task)) return this
        val latest = EditTaskFields(task)
        val locationChanged = current.place != base.place || current.placeId != base.placeId
        return EditTaskDraft(task.version, latest, current.copy(
            title = if (current.title == base.title) latest.title else current.title,
            detail = if (current.detail == base.detail) latest.detail else current.detail,
            place = if (locationChanged) current.place else latest.place,
            placeId = if (locationChanged) current.placeId else latest.placeId,
            deadline = if (current.deadline == base.deadline) latest.deadline else current.deadline,
            reminder = if (current.reminder == base.reminder) latest.reminder else current.reminder
        ), conflict = true)
    }

    fun pack(): Bundle = Bundle().apply {
        putInt("baseVersion", baseVersion)
        putBundle("base", base.pack())
        putBundle("current", current.pack())
        putBoolean("conflict", conflict)
    }

    companion object {
        fun unpack(bundle: Bundle): EditTaskDraft? {
            val base = bundle.getBundle("base") ?: return null
            val current = bundle.getBundle("current") ?: return null
            return EditTaskDraft(bundle.getInt("baseVersion"), EditTaskFields.unpack(base),
                EditTaskFields.unpack(current), bundle.getBoolean("conflict"))
        }
    }
}
