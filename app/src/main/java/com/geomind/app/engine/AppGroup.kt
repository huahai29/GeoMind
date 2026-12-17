package com.geomind.app.engine

/**
 * Tab 1 事项清单 5 大 App 种类分组（对齐 DESIGN.md v2.3）
 */
enum class AppGroup(val label: String, val emoji: String) {
    SHOPPING_DELIVERY("购物与快递", "🛒"),
    SOCIAL_GROUP("社交与通知群", "💬"),
    CAMPUS_STUDY("校园与学习", "🎓"),
    BILL_LIFE("账单与生活", "💳"),
    MANUAL("手动自建", "✍️");

    val displayTitle: String get() = "$emoji $label"
}
