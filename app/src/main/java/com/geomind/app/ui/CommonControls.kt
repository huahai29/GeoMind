package com.geomind.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandGreen

@Composable
internal fun BadgePill(text: String, bg: Color, fg: Color) {
    Surface(color = bg, shape = RoundedCornerShape(99.dp)) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
internal fun PermissionRow(title: String, granted: Boolean, onAction: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                text = if (granted) "已授权 ✓" else "未授权（可点右侧前往开启）",
                fontSize = 11.sp,
                color = if (granted) BrandGreen else BrandAmber
            )
        }
        TextButton(onClick = onAction) {
            Text(if (granted) "去管理" else "去开启")
        }
    }
}

internal fun backgroundGuide(manufacturer: String): String = when (manufacturer.lowercase()) {
    "vivo", "iqoo" -> "① 电池中允许知途后台高耗电  ② 权限管理中允许自启动"
    "xiaomi", "redmi" -> "① 应用省电策略设为无限制  ② 允许后台自启动"
    "oppo", "oneplus", "realme" -> "① 应用耗电管理允许后台活动  ② 允许自启动"
    "huawei", "honor" -> "① 在兼容 Android 的系统中打开应用启动管理  ② 改为手动并允许自启动、后台活动"
    "samsung" -> "① 从深度休眠应用中移出知途  ② 应用电池设置选择不受限制"
    else -> "① 打开知途应用详情中的电池设置  ② 允许后台使用并选择不受限制"
}

internal fun Context.openSystemSettings(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "当前设备无法打开此页面，请从系统设置进入。", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "当前设备限制打开此页面，请从系统设置进入。", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
