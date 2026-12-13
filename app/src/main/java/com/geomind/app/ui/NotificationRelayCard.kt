package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
    Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("通知云解析", fontWeight = FontWeight.Bold)
            Text(if (endpoint == null) "当前使用本地解析。" else "云解析已开启，服务不可用时会使用本地解析。", fontSize = 12.sp)
            Text("开启后，白名单通知中本地未识别的正文片段经过脱敏后可能发送到云端解析。", fontSize = 12.sp)
            if (endpoint == null) {
                enableError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (endpoint == null) {
                    TextButton(enabled = !enabling, onClick = {
                        enabling = true
                        enableError = null
                        onEnable { failure ->
                            enableError = failure
                            enabling = false
                        }
                    }) { Text(if (enabling) "正在开启…" else "开启云解析") }
                } else {
                    TextButton(onClick = onDisable) { Text("关闭云解析") }
                }
                TextButton(enabled = !enabling, onClick = { editing = true }) { Text("自定义代理") }
            }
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
