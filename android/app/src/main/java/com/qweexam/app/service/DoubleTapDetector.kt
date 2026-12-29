package com.qweexam.app.service

import kotlin.math.hypot

/**
 * 双击隐藏悬浮窗的设置（v2.5，纯 Kotlin，可 JVM 单测）。
 * 默认：开启、间隔 500ms、坐标容差 48dp、生效区域全屏。
 */
data class DoubleTapSettings(
    val enabled: Boolean = true,
    val intervalMs: Long = DEFAULT_INTERVAL_MS,
    val toleranceDp: Float = DEFAULT_TOLERANCE_DP,
    /** 生效区域位掩码：bit0 左上、bit1 右上、bit2 左下、bit3 右下；0 = 全屏（默认） */
    val zonesMask: Int = FULL_SCREEN_MASK
) {
    companion object {
        const val DEFAULT_INTERVAL_MS = 500L
        const val MIN_INTERVAL_MS = 200L
        const val MAX_INTERVAL_MS = 1000L
        const val DEFAULT_TOLERANCE_DP = 48f
        const val MIN_TOLERANCE_DP = 16f
        const val MAX_TOLERANCE_DP = 120f
        const val FULL_SCREEN_MASK = 0
        const val ALL_ZONES_MASK = 0b1111

        fun clampInterval(v: Long): Long = v.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        fun clampTolerance(v: Float): Float = v.coerceIn(MIN_TOLERANCE_DP, MAX_TOLERANCE_DP)

        /** 只保留低 4 位；4 个区域全选等价于全屏（0），避免与「全屏」二义 */
        fun sanitizeMask(mask: Int): Int {
            val m = mask and ALL_ZONES_MASK
            return if (m == ALL_ZONES_MASK) FULL_SCREEN_MASK else m
        }

        /** 解析持久化值（缺失/非法回退默认，并夹紧到合法范围） */
        fun parse(enabled: String?, interval: String?, tolerance: String?, zones: String?): DoubleTapSettings {
            val e = when (enabled?.trim()?.lowercase()) {
                "false", "0" -> false
                else -> true
            }
            val i = clampInterval(interval?.trim()?.toLongOrNull() ?: DEFAULT_INTERVAL_MS)
            val t = clampTolerance(tolerance?.trim()?.toFloatOrNull() ?: DEFAULT_TOLERANCE_DP)
            val mask = sanitizeMask(zones?.trim()?.toIntOrNull() ?: FULL_SCREEN_MASK)
            return DoubleTapSettings(e, i, t, mask)
        }
    }
}

/**
 * 「快速双击」判定器（v2.5，纯 Kotlin，可单测）。
 * 由悬浮窗在每次触摸按下时喂入屏幕坐标（窗口内 ACTION_DOWN 或窗口外 ACTION_OUTSIDE）。
 * 规则：两次按下时间差在 0..intervalMs 内、欧氏距离 ≤ tolerancePx，且坐标位于启用区域。
 * 命中一次后立即重置，避免三连击重复触发。
 */
class DoubleTapDetector {

    var intervalMs: Long = DoubleTapSettings.DEFAULT_INTERVAL_MS
    var tolerancePx: Float = 144f // 调用方按 density 设置（默认 48dp × 3）
    var zoneMask: Int = DoubleTapSettings.FULL_SCREEN_MASK

    private var hasLast = false
    private var lastAt = 0L
    private var lastX = 0f
    private var lastY = 0f

    fun reset() {
        hasLast = false
    }

    fun onTouchDown(x: Float, y: Float, nowMs: Long, screenW: Int, screenH: Int): Boolean {
        if (!inEnabledZone(x, y, screenW, screenH)) {
            reset()
            return false
        }
        val hit = hasLast &&
            nowMs - lastAt in 0..intervalMs &&
            hypot(x - lastX, y - lastY) <= tolerancePx
        if (hit) {
            reset()
            return true
        }
        hasLast = true
        lastAt = nowMs
        lastX = x
        lastY = y
        return false
    }

    /** 四个等面积象限：bit0 左上、bit1 右上、bit2 左下、bit3 右下；zoneMask=0 全屏 */
    fun inEnabledZone(x: Float, y: Float, screenW: Int, screenH: Int): Boolean {
        val mask = DoubleTapSettings.sanitizeMask(zoneMask)
        if (mask == DoubleTapSettings.FULL_SCREEN_MASK) return true
        if (screenW <= 0 || screenH <= 0) return true
        val quadrant = (if (y >= screenH / 2f) 2 else 0) + (if (x >= screenW / 2f) 1 else 0)
        return (mask and (1 shl quadrant)) != 0
    }
}
