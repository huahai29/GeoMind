package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import com.geomind.app.service.NotificationCloudSettings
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
    val context = LocalContext.current
    val custom by NotificationCloudSettings.savedCustom.collectAsState()
    val includeImports by NotificationCloudSettings.imports.collectAsState()
    var enabling by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }
    var confirm by remember(endpoint, custom) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("L2 · DeepSeek 云端语义增强（脱敏）", Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Switch(checked = endpoint != null, enabled = !enabling, onCheckedChange = {
            enableError = null
            if (it) confirm = true else onDisable()
        })
    }
    Text(if (endpoint == null) "仅在本机解析。开启后，复杂通知可由云端辅助理解。"
        else "仅补充本机未识别的已授权内容，离线时在本机核对。", fontSize = 12.sp)
    enableError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    if (endpoint != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("粘贴与截图识字结果也允许云解析", Modifier.weight(1f), fontSize = 12.sp)
            Switch(checked = includeImports == true, onCheckedChange = {
                if (it) confirm = true else NotificationCloudSettings.setImportConsent(context, false)
            })
        }
    }
    if (confirm) {
        val savedEndpoint = custom
        val provider = if (savedEndpoint == null) "团队中转调用 DeepSeek"
            else "已设置的代理（${android.net.Uri.parse(savedEndpoint).host}）及其模型"
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text(if (endpoint == null) "允许使用云端语义增强？" else "允许粘贴和截图使用云解析？") },
            text = {
                val scope = if (endpoint == null) "已授权的通知" else "粘贴文本与截图在本机识别出的文字"
                Text("仅将${scope}中本机未能解析的脱敏片段、来源类别和可用的发送时间交由${provider}处理。不发送已有待办或原图。脱敏可能不完整，可随时关闭。")
            },
            confirmButton = { TextButton(onClick = {
                confirm = false
                if (endpoint == null) {
                    enabling = true
                    val finished: (String?) -> Unit = { enableError = it; enabling = false }
                    if (savedEndpoint == null) onEnable(finished)
                    else onConfigure(savedEndpoint, "", finished)
                } else {
                    NotificationCloudSettings.setImportConsent(context, true)
                }
            }) { Text("同意开启") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
}

/** 既有自定义配置的管理入口只在折叠诊断区中出现，暂停不丢失加密配置。 */
@Composable
internal fun RelayDiagnostics(
    onEnable: ((String?) -> Unit) -> Unit,
    onConfigure: (String, String, (String?) -> Unit) -> Unit
) {
    val saved by NotificationCloudSettings.savedCustom.collectAsState()
    val endpoint = saved ?: return
    var editing by remember(endpoint) { mutableStateOf(false) }
    var restore by remember { mutableStateOf(false) }
    var enabling by remember { mutableStateOf(false) }
    var enableError by remember { mutableStateOf<String?>(null) }
    Text("已保存自定义代理 · 关闭时保留地址和加密令牌", fontSize = 12.sp)
    Row {
        TextButton(enabled = !enabling, onClick = { editing = true }) { Text("管理代理") }
        TextButton(enabled = !enabling, onClick = { restore = true }) { Text("恢复团队中转") }
    }
    enableError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    if (restore) {
        AlertDialog(onDismissRequest = { restore = false },
            title = { Text("恢复并启用团队中转？") },
            text = { Text("成功后将替换自定义代理。已授权通知中本机无法解析的脱敏文字、来源类别和可用时间将经团队中转交由 DeepSeek 处理。不发送已有待办或原图，粘贴和截图需重新授权，可随时关闭。") },
            confirmButton = { TextButton(onClick = {
                restore = false
                enabling = true
                onEnable { failure -> enableError = failure; enabling = false }
            }) { Text("同意并恢复") } },
            dismissButton = { TextButton(onClick = { restore = false }) { Text("取消") } })
    }
    if (editing) {
        var address by remember { mutableStateOf(endpoint) }
        var token by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!saving) editing = false },
            title = { Text("自定义代理") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("仅信任的代理才可使用。已授权通知的脱敏片段、来源类别与时间将交给该代理及其模型处理。不发送已有待办或原图，粘贴和截图需重新授权，可随时关闭。", fontSize = 12.sp)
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
