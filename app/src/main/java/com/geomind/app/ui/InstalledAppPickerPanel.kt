package com.geomind.app.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.engine.AppGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class InstalledAppOption(
    val packageName: String,
    val label: String
)

private fun queryLaunchableInstalledApps(
    context: Context,
    excludePackages: Set<String>
): List<InstalledAppOption> {
    val pm = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrDefault(emptyList())
    val seen = LinkedHashMap<String, InstalledAppOption>()
    for (info in resolved) {
        val pkg = info.activityInfo?.packageName ?: continue
        if (pkg == context.packageName || pkg in excludePackages || pkg in seen) continue
        val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault("")
            .ifEmpty { pkg }
        seen[pkg] = InstalledAppOption(packageName = pkg, label = label)
    }
    return seen.values.sortedBy { it.label.lowercase() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InstalledAppPickerPanel(
    group: AppGroup,
    existingPackages: Set<String>,
    onSelectApp: (InstalledAppOption) -> Unit
) {
    val context = LocalContext.current
    var query by remember(group) { mutableStateOf("") }
    var installedApps by remember(group, existingPackages) { mutableStateOf<List<InstalledAppOption>>(emptyList()) }
    var loaded by remember(group, existingPackages) { mutableStateOf(false) }

    LaunchedEffect(group, existingPackages) {
        installedApps = withContext(Dispatchers.IO) {
            queryLaunchableInstalledApps(context, existingPackages)
        }
        loaded = true
    }

    val filtered = remember(installedApps, query) {
        val kw = query.trim()
        if (kw.isEmpty()) installedApps.take(18)
        else installedApps.filter {
            it.label.contains(kw, ignoreCase = true) || it.packageName.contains(kw, ignoreCase = true)
        }.take(18)
    }

    Surface(
        color = Color(0xFFF8FAFC),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "从本机已安装 App 中选择加入「${group.label}」（通用四字段提取，支持对话框级过滤）：",
                fontSize = 11.sp,
                color = Color(0xFF64748B)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索本机已安装 App 名称或包名…", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (!loaded) {
                Text("正在读取本机已安装应用列表…", fontSize = 11.sp, color = Color(0xFF64748B))
            } else if (filtered.isEmpty()) {
                Text("未找到匹配的已安装应用", fontSize = 11.sp, color = Color(0xFF64748B))
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    filtered.forEach { app ->
                        AssistChip(
                            onClick = { onSelectApp(app) },
                            label = { Text("+ ${app.label}", fontSize = 12.sp) }
                        )
                    }
                }
            }
        }
    }
}
