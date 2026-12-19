package com.geomind.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.sp
import com.geomind.app.engine.FollowedConversation
import com.geomind.app.service.UNNAMED_CONVERSATION

internal fun matchesDiscoveryFilter(name: String, filter: String): Boolean =
    name == UNNAMED_CONVERSATION || name.contains(filter.trim(), ignoreCase = true)

@Composable
internal fun VerifiedRow(candidate: FollowedConversation, add: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(candidate.name)
            Text(if (candidate.name == UNNAMED_CONVERSATION) "身份已核验，缺少会话名称，暂不能加入"
                else "系统已核验 · " + candidate.conversationKey.orEmpty().takeLast(6), fontSize = 11.sp)
        }
        TextButton(onClick = add, enabled = candidate.name != UNNAMED_CONVERSATION, modifier = Modifier.semantics {
            contentDescription = "加入监听对话框 ${candidate.name}"
        }) { Text("+ 加入") }
    }
}

@Composable
internal fun PendingRows(names: Collection<String>, refresh: () -> Unit) {
    if (names.isEmpty()) return
    names.forEach { name ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name)
                Text("已发现，待核验", fontSize = 11.sp)
            }
            TextButton(onClick = refresh) { Text("重新核验") }
        }
    }
    Text("未核验会话无法读取正文。若系统未提供会话身份，请到清单粘贴文本或导入截图。", fontSize = 12.sp)
}

internal fun discoveryBlockReason(
    appEnabled: Boolean, masterEnabled: Boolean, granted: Boolean, connected: Boolean, connecting: Boolean
): String? = when {
    !masterEnabled -> "消息感知已关闭。"
    !appEnabled -> "请先勾选该应用。"
    !granted -> "请在系统设置授予知途通知使用权。"
    connecting -> "正在恢复监听，连接后会自动检查通知栏。"
    !connected -> "通知使用权已授权，监听服务未连接。点「重试」恢复连接。"
    else -> null
}
