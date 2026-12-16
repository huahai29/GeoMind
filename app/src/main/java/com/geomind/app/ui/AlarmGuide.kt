package com.geomind.app.ui

internal fun backgroundGuide(manufacturer: String): String = when (manufacturer.trim().lowercase()) {
    "vivo", "iqoo" -> "① 设置 → 电池 → 后台耗电管理，允许知途后台高耗电  ② 权限管理 → 自启动，允许知途"
    "xiaomi", "redmi", "poco" -> "① 应用管理 → 知途 → 省电策略，设为无限制  ② 权限管理 → 后台自启动，允许知途"
    "oppo", "oneplus", "realme" -> "① 电池 → 应用耗电管理 → 知途，允许后台活动  ② 应用管理 → 自启动管理，允许知途"
    "huawei", "honor" -> "① 在兼容 Android 的系统中打开电池 → 应用启动管理 → 知途  ② 改为手动并允许自启动、后台活动"
    "samsung" -> "① 电池 → 后台使用限制，从深度休眠应用中移出知途  ② 知途应用详情 → 电池，选择不受限制"
    else -> "① 打开知途应用详情中的电池设置  ② 允许后台使用并选择不受限制"
}
