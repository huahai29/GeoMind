package com.geomind.app.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.ui.theme.BrandRed

internal fun lateReminder(deadline: Long?, reminder: Long?) =
    deadline != null && reminder != null && reminder > deadline

internal fun shiftedReminder(old: TaskEntity?, deadline: Long?, now: Long): Long? {
    val previous = old?.deadlineMillis ?: return null
    val alarm = old.remindAtMillis ?: return null
    if (deadline == null || deadline == previous || alarm >= previous || old.snoozedFromMillis != null) return null
    return (deadline - (previous - alarm)).takeIf { it > now && it < deadline }
}

@Composable
internal fun LateReminderWarning(
    old: TaskEntity?, deadline: Long?, reminder: Long?, accepted: Boolean, saving: Boolean,
    format: (Long?) -> String, onShift: (Long) -> Unit, onAccept: () -> Unit
) {
    if (!lateReminder(deadline, reminder)) return
    Text("闹钟 ${format(reminder)} 晚于事项时间 ${format(deadline)}。请调整、关闭或明确保留。", color = BrandRed)
    shiftedReminder(old, deadline, System.currentTimeMillis())?.let { suggested ->
        TextButton(enabled = !saving, onClick = { onShift(suggested) }) {
            Text("保持原提前量，改到 ${format(suggested)}")
        }
    }
    TextButton(enabled = !saving && !accepted, onClick = onAccept) {
        Text(if (accepted) "已确认保留较晚的闹钟" else "仍保留较晚的闹钟")
    }
}
