package com.qweexam.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 双击隐藏判定与设置解析测试（v2.5） */
class DoubleTapDetectorTest {

    private fun detector(
        interval: Long = 500,
        tolerance: Float = 144f,
        mask: Int = 0
    ) = DoubleTapDetector().apply {
        this.intervalMs = interval
        this.tolerancePx = tolerance
        this.zoneMask = mask
    }

    @Test
    fun quickTapWithinTolerance_triggers_andResets() {
        val d = detector()
        assertFalse(d.onTouchDown(500f, 800f, 1000, 1080, 2400))
        assertTrue(d.onTouchDown(540f, 820f, 1300, 1080, 2400)) // 300ms 内、距离 44.7px
        // 命中后已重置，第三次靠近的点击不能再次触发
        assertFalse(d.onTouchDown(540f, 820f, 1500, 1080, 2400))
    }

    @Test
    fun intervalExceeded_doesNotTrigger_andBecomesNewFirstTap() {
        val d = detector(interval = 500)
        assertFalse(d.onTouchDown(500f, 500f, 1000, 1080, 2400))
        assertFalse(d.onTouchDown(500f, 500f, 1501, 1080, 2400)) // 超 501ms
        assertTrue(d.onTouchDown(510f, 500f, 1800, 1080, 2400))  // 以上一次为新第一击
    }

    @Test
    fun intervalBoundary_isInclusive() {
        val d = detector(interval = 500)
        assertFalse(d.onTouchDown(100f, 100f, 1000, 1080, 2400))
        assertTrue(d.onTouchDown(100f, 100f, 1500, 1080, 2400))
    }

    @Test
    fun distanceExceeded_doesNotTrigger_andBecomesNewFirstTap() {
        val d = detector(tolerance = 100f)
        assertFalse(d.onTouchDown(100f, 100f, 1000, 1080, 2400))
        assertFalse(d.onTouchDown(100f, 201f, 1100, 1080, 2400)) // 距离 101px > 100
        assertTrue(d.onTouchDown(100f, 202f, 1200, 1080, 2400))  // 与上一击距离 1px
    }

    @Test
    fun distanceBoundary_isInclusive() {
        val d = detector(tolerance = 100f)
        assertFalse(d.onTouchDown(100f, 100f, 1000, 1080, 2400))
        assertTrue(d.onTouchDown(200f, 100f, 1100, 1080, 2400))
    }

    @Test
    fun backwardTimestamp_doesNotTrigger() {
        val d = detector()
        assertFalse(d.onTouchDown(100f, 100f, 2000, 1080, 2400))
        assertFalse(d.onTouchDown(100f, 100f, 1500, 1080, 2400))
    }

    @Test
    fun fullScreenMask_matchesAnyQuadrant() {
        val d = detector(mask = 0)
        val quadrants = listOf(10f to 10f, 1070f to 10f, 10f to 2390f, 1070f to 2390f)
        quadrants.forEach { (x, y) ->
            assertTrue(d.inEnabledZone(x, y, 1080, 2400))
            assertFalse(d.onTouchDown(x, y, 100, 1080, 2400)) // 第一击
            assertTrue(d.onTouchDown(x, y, 300, 1080, 2400))
        }
    }

    @Test
    fun zoneMask_onlySelectedQuadrantsTrigger() {
        val topLeft = 0b0001
        val bottomRight = 0b1000
        val d = detector(mask = topLeft or bottomRight)

        assertTrue(d.inEnabledZone(100f, 100f, 1080, 2400))
        assertFalse(d.inEnabledZone(1000f, 100f, 1080, 2400))
        assertFalse(d.inEnabledZone(100f, 2300f, 1080, 2400))
        assertTrue(d.inEnabledZone(1000f, 2300f, 1080, 2400))

        // 区域外按下不触发，并且会打断未完成的第一击
        assertFalse(d.onTouchDown(100f, 100f, 1000, 1080, 2400))
        assertFalse(d.onTouchDown(1000f, 100f, 1100, 1080, 2400)) // 右上：禁用
        assertFalse(d.onTouchDown(100f, 100f, 1200, 1080, 2400)) // 应为新第一击
        assertTrue(d.onTouchDown(110f, 105f, 1400, 1080, 2400))  // 左上：允许
        assertFalse(d.onTouchDown(1000f, 2300f, 1500, 1080, 2400))
        assertTrue(d.onTouchDown(1010f, 2305f, 1700, 1080, 2400)) // 右下：允许
    }

    @Test
    fun quadrantBoundary_belongsToRightBottom() {
        val d = detector(mask = 0b0010) // 仅右上
        assertTrue(d.inEnabledZone(540f, 100f, 1080, 2400))   // x == w/2 → 右
        assertFalse(d.inEnabledZone(539f, 100f, 1080, 2400))  // 左
        assertFalse(d.inEnabledZone(540f, 1200f, 1080, 2400)) // y == h/2 → 下
        assertTrue(d.inEnabledZone(540f, 1199f, 1080, 2400))
    }

    @Test
    fun reset_discardsPendingFirstTap() {
        val d = detector()
        assertFalse(d.onTouchDown(100f, 100f, 1000, 1080, 2400))
        d.reset()
        assertFalse(d.onTouchDown(100f, 100f, 1100, 1080, 2400))
    }

    @Test
    fun settings_defaults() {
        val s = DoubleTapSettings.parse(null, null, null, null)
        assertTrue(s.enabled)
        assertEquals(500L, s.intervalMs)
        assertEquals(48f, s.toleranceDp, 0.001f)
        assertEquals(0, s.zonesMask)
    }

    @Test
    fun settings_parseAndClamp() {
        val s = DoubleTapSettings.parse("false", "50", "999", "5")
        assertFalse(s.enabled)
        assertEquals(DoubleTapSettings.MIN_INTERVAL_MS, s.intervalMs)
        assertEquals(DoubleTapSettings.MAX_TOLERANCE_DP, s.toleranceDp, 0.001f)
        assertEquals(0b0101, s.zonesMask)

        val high = DoubleTapSettings.parse("1", "5000", "-3", "15")
        assertTrue(high.enabled)
        assertEquals(DoubleTapSettings.MAX_INTERVAL_MS, high.intervalMs)
        assertEquals(DoubleTapSettings.MIN_TOLERANCE_DP, high.toleranceDp, 0.001f)
        assertEquals(0, high.zonesMask) // 四区全选 → 全屏
    }

    @Test
    fun sanitizeMask_allFourMeansFullScreen() {
        assertEquals(0, DoubleTapSettings.sanitizeMask(0b1111))
        assertEquals(0, DoubleTapSettings.sanitizeMask(0))
        assertEquals(0b1011, DoubleTapSettings.sanitizeMask(0b1011))
        assertEquals(0b0011, DoubleTapSettings.sanitizeMask(0b110011))
    }
}
