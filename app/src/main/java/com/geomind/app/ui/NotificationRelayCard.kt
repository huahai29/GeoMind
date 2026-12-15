package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun NotificationRelayCard(
    endpoint: String?,
    onEnable: ((String?) -> Unit) -> Unit,
    onConfigure: (String, String, (String?) -> Unit) -> Unit,
    onDisable: () -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    var enabling by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    var includeImports by remember(endpoint) {
        mutableStateOf(com.geomind.app.service.NotificationCloudSettings.importConsent(context) == true)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("AI 云端语义增强（脱敏）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        androidx.compose.material3.Switch(checked = endpoint != null, enabled = !enabling, onCheckedChange = {
            if (it) confirm = true else onDisable()
        })
    }
    Text(if (endpoint == null) "本机解析已启用" else "白名单通知已启用云端补充，离线时在本机核对", fontSize = 12.sp)
    enableError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    if (endpoint != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("粘贴与截图识字结果也允许云解析", fontSize = 12.sp)
            androidx.compose.material3.Switch(checked = includeImports, onCheckedChange = {
                if (it) confirm = true else {
                    includeImports = false
                    com.geomind.app.service.NotificationCloudSettings.setImportConsent(context, false)
                }
            })
        }
    }
    if (confirm) {
        var imports by remember { mutableStateOf(endpoint != null) }
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("允许使用云端语义增强？") },
            text = {
                Column {
                    Text("本机先解析。未识别的白名单通知片段经脱敏后，连同来源类别和可用的发送时间发给已配置的代理。默认通过团队中转调用 DeepSeek。不会发送已有待办或原图。脱敏可能不完整，可随时关闭。")
                    if (endpoint == null) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(imports, { imports = it })
                        Text("也允许粘贴与截图的脱敏文字片段")
                    } else Text("这次授权将扩展至粘贴与截图的脱敏文字片段。")
                }
            },
            confirmButton = { TextButton(onClick = {
                confirm = false
                includeImports = imports
                com.geomind.app.service.NotificationCloudSettings.setImportConsent(context, imports)
                if (endpoint == null) {
                    enabling = true
                    onEnable { failure -> enableError = failure; enabling = false }
                }
            }) { Text("同意开启") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
    if (endpoint != null && endpoint != com.geomind.app.BuildConfig.NOTIFICATION_RELAY_URL) {
        Disclosure("代理诊断与管理") {
            Text("已配置自定义代理", fontSize = 12.sp)
            TextButton(onClick = { editing = true }) { Text("管理代理") }
            TextButton(enabled = !enabling, onClick = {
                enabling = true
                onEnable { failure -> enableError = failure; enabling = false }
            }) { Text("恢复团队中转") }
        }
    }
    if (editing) {
        var address by remember { mutableStateOf(endpoint.orEmpty()) }
        var token by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!saving) editing = false },
            title = { Text("自定义代理") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(address, { address = it; error = null }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("HTTPS 代理完整地址") })
                    OutlinedTextField(token, { token = it; error = null }, Modifier.fillMaxWidth(),
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text("代理访问令牌") })
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                }
            },
            confirmButton = {
                Button(enabled = !saving && address.isNotBlank() && token.isNotBlank(), onClick = {
                    saving = true
                    onConfigure(address, token) { failure ->
                        saving = false
                        if (failure == null) editing = false else error = failure
                    }
                }) { Text("保存并启用") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { editing = false }) { Text("取消") } }
        )
    }
}
