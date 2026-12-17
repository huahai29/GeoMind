package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.PatchField
import com.geomind.app.ui.theme.BrandBlue

@Composable
internal fun ProposalComparisonCard(
    old: TaskEntity,
    suggested: TaskEntity,
    reminder: Long?,
    date: (Long?) -> String,
    kept: Set<PatchField>,
    saving: Boolean,
    onKeep: (PatchField, Boolean) -> Unit
) {
    // 取件码与柜号、账单与扣款日期要整体确认。
    val independent = old.category != TaskCategory.DELIVERY && old.category != TaskCategory.BILL
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F7FB))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(old.title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (old.title != suggested.title) Text("新标题  ${suggested.title}", color = BrandBlue)
            if (old.category != suggested.category) Text("新分类  ${suggested.category.label}", color = BrandBlue)
            HorizontalDivider()
            ReviewField("时间", old.deadlineMillis?.let(date), suggested.deadlineMillis?.let(date),
                independent && old.deadlineMillis != null, PatchField.DEADLINE in kept, saving) {
                onKeep(PatchField.DEADLINE, it)
            }
            ReviewField("地点", old.placeKeyword, suggested.placeKeyword,
                independent && (old.placeId != null || !old.placeKeyword.isNullOrBlank()), PatchField.PLACE in kept, saving) {
                onKeep(PatchField.PLACE, it)
            }
            if (old.detail != suggested.detail) {
                ReviewField("备注", old.detail, suggested.detail)
            }
            if (old.remindAtMillis != reminder) {
                ReviewField("提醒", old.remindAtMillis?.let(date), reminder?.let(date))
            }
        }
    }
}

@Composable
private fun ReviewField(
    label: String,
    before: String?,
    after: String?,
    selectable: Boolean = false,
    keep: Boolean = false,
    saving: Boolean = false,
    onKeep: (Boolean) -> Unit = {}
) {
    val muted = Color(0xFF526177)
    if (before == after) {
        Text("$label  ${before ?: "未设"}", fontSize = 13.sp, color = muted)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(if (before.isNullOrBlank()) "补充$label" else label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        if (!before.isNullOrBlank()) {
            Text("原值  $before", fontSize = 13.sp, color = if (keep) BrandBlue else muted)
        }
        val next = after?.takeIf { it.isNotBlank() } ?: "清除$label"
        Text(if (before.isNullOrBlank()) next else "新值  $next",
            color = if (keep) muted else BrandBlue, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        if (selectable) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = keep, enabled = !saving, onClick = { onKeep(true) },
                    label = { Text("保留原$label") })
                FilterChip(selected = !keep, enabled = !saving, onClick = { onKeep(false) },
                    label = { Text("采用新$label") })
            }
        }
    }
}
