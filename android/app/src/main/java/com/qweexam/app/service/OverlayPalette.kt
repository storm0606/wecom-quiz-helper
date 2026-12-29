package com.qweexam.app.service

/**
 * 悬浮窗背景预设色板 + 明暗判定（纯 Kotlin，可 JVM 单测）。
 * v2.6：在原有深色系与「无色」之外新增浅色系（淡淡的底色）；浅色背景时悬浮窗文字自动切换为深色。
 */
object OverlayPalette {

    /** 无色/透明（alpha = 0）：无填充、无描边，白字加暗色阴影 */
    const val TRANSPARENT = "#00000000"

    /** 判定为浅色的感知亮度阈值（0..255 加权亮度；现有深色预设最高约 137，浅色预设最低约 225） */
    const val LIGHT_THRESHOLD = 180

    /** 预设色板（名称 → #AARRGGBB），顺序即设置页色块顺序与默认轮换顺序 */
    val PRESETS: List<Pair<String, String>> = listOf(
        "无色" to TRANSPARENT,
        "默认蓝" to "#E61A73E8",
        "深蓝" to "#E6174EA6",
        "绿色" to "#E60FA958",
        "橙色" to "#E6E8710A",
        "紫色" to "#E67B1FA2",
        "红色" to "#E6C62828",
        "深灰" to "#E6374A5B",
        // 浅色系（v2.6）：淡淡的底色，文字自动切换深色
        "浅蓝" to "#E6E3F2FD",
        "浅绿" to "#E6E8F5E9",
        "浅黄" to "#E6FFF8E1",
        "浅粉" to "#E6FCE4EC",
        "浅紫" to "#E6F3E5F5",
        "浅灰" to "#E6ECEFF1"
    )

    /** 感知亮度（0..255，YIQ 加权：0.299R + 0.587G + 0.114B，忽略 alpha） */
    fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }

    /** 是否浅色背景（浅色 → 悬浮窗文字用深色；透明/深色 → 白字） */
    fun isLight(color: Int): Boolean = luminance(color) >= LIGHT_THRESHOLD
}
