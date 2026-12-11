package com.geomind.app.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Android 官方通知栏监听服务骨架（Phase 3 全量启用）
 *
 * 隐私边界：
 * 1. 仅在用户在系统设置手动授权“通知使用权”且 App 隐私开关开启时运行；
 * 2. 严格执行 App 白名单过滤（默认允许短信/菜鸟/学习通，私人聊天默认关闭）；
 * 3. 自动丢弃包含银行/登录“验证码”字样的敏感通知。
 */
class GeoMindNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString().orEmpty()
        val merged = "$title $text".trim()
        if (merged.isBlank()) return

        // 安全护栏：天然隔离登录/支付验证码
        if (merged.contains("验证码") || merged.contains("动态密码")) return

        // Phase 3 将在此接入白名单校验 + LocalTaskParser / DeepSeek L2 解析队列
        lastCapturedPreview = "[$pkg] ${merged.take(40)}"
    }

    companion object {
        @Volatile
        var lastCapturedPreview: String? = null
    }
}
