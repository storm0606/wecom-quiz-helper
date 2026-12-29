package com.qweexam.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 应用设置表（v1.2）：键值对，用于匹配范围/当前题库等 */
@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val key: String,
    val value: String
)

/** 设置键 */
object AppSettingsKeys {
    const val MATCH_MODE = "match_mode"          // all / specific
    const val CURRENT_BANK_ID = "current_bank_id"
    const val OVERLAY_FEEDBACK = "overlay_feedback"   // none / flash / color
    const val OVERLAY_COLORS = "overlay_colors"       // 逗号分隔的 #AARRGGBB 列表（轮换色板）
    const val OVERLAY_BG_COLOR = "overlay_bg_color"   // 旧版单色（兼容读取）
    // v2.5 双击隐藏悬浮窗
    const val DOUBLE_TAP_HIDE_ENABLED = "double_tap_hide_enabled"         // true / false（默认 true）
    const val DOUBLE_TAP_HIDE_INTERVAL_MS = "double_tap_hide_interval_ms" // 200–1000，默认 500
    const val DOUBLE_TAP_HIDE_TOLERANCE_DP = "double_tap_hide_tolerance_dp" // 16–120，默认 48
    const val DOUBLE_TAP_HIDE_ZONES = "double_tap_hide_zones"             // 位掩码 0=全屏；bit0..3 四象限
}
