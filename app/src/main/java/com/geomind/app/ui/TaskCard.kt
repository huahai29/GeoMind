package com.geomind.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.PatchField
import com.geomind.app.engine.missingScheduleFields
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft

@Composable
internal fun TaskCard(
    task: TaskEntity,
    pendingReminder: Boolean,
    formatTime: (Long?) -> String,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggle, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = if (task.isCompleted) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (task.isCompleted) BrandGreen else BrandBlue
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        textDecoration = if (task.isCompleted) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (task.isCompleted) Color.Gray else Color(0xFF0F172A)
                    )
                    val missing = task.missingScheduleFields()
                    if (missing.isNotEmpty()) {
                        val fields = buildList {
                            if (PatchField.DEADLINE in missing) add("时间")
                            if (PatchField.PLACE in missing) add("地点")
                        }
                        Text(fields.joinToString("、") + "待补充", fontSize = 12.sp, color = Color(0xFF64748B))
                    }
                    if (task.detail.isNotBlank()) {
                        Text(text = task.detail, fontSize = 13.sp, color = Color(0xFF334155))
                    }
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = "编辑/改期/改教室", tint = BrandBlue)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = Color(0xFF94A3B8))
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BadgePill(task.category.label, Color(0xFFF1F5F9), Color(0xFF475569))
                if (task.version > 1) BadgePill("已更新 v${task.version}", BrandAmberSoft, BrandAmber)
                task.placeKeyword?.let {
                    if (task.placeId != null) {
                        BadgePill("📍 $it", BrandGreenSoft, BrandGreen)
                    } else {
                        BadgePill("📍 $it · 新地点待选点", BrandAmberSoft, BrandAmber)
                    }
                }
                task.remindAtMillis?.takeIf { !task.isCompleted }?.let {
                    when (task.reminderResolution) {
                        com.geomind.app.data.entity.ReminderResolution.MISSED ->
                            BadgePill("已错过提醒 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                        com.geomind.app.data.entity.ReminderResolution.SUBMITTED ->
                            BadgePill("通知已提交 ${formatTime(it)}", BrandBlueSoft, BrandBlue)
                        null -> if (pendingReminder) BadgePill("提醒待同步 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                            else BadgePill("🔔 提醒 ${formatTime(it)}", BrandBlueSoft, BrandBlue)
                    }
                }
                task.deadlineMillis?.let {
                    BadgePill("⏰ 截止 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                }
                task.sourceApp?.let {
                    BadgePill("来源: $it", BrandBlueSoft, BrandBlue)
                }
            }

            task.sourceQuote?.takeIf { it.isNotBlank() }?.let { quote ->
                Text(
                    text = "原文：「$quote」",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
            }
        }
    }
}
