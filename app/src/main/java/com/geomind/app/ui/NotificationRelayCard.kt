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
    onConfigure: (String, String, (String?) -> Unit) -> Unit,
    onDisable: () -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("通知云解析", fontWeight = FontWeight.Bold)
            Text(if (endpoint == null) "当前使用本地解析。" else "代理已启用，复杂通知可使用云解析。", fontSize = 12.sp)
            Text("开启后，白名单通知中本地未识别的脱敏正文片段可能发送到所配置的代理。", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { editing = true }) { Text(if (endpoint == null) "配置代理" else "更换代理") }
                if (endpoint != null) TextButton(onClick = onDisable) { Text("关闭云解析") }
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
            title = { Text("启用通知云解析") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(address, { address = it; error = null }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("HTTPS 代理完整地址") })
                    OutlinedTextField(token, { token = it; error = null }, Modifier.fillMaxWidth(),
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text("代理访问令牌") })
                    error?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error, fontSize = 12.sp) }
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
