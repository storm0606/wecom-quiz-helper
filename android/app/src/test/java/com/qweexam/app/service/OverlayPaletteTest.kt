package com.qweexam.app.service

import com.qweexam.app.data.repository.AnswerRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.6 调色板与浅色判定单测 */
class OverlayPaletteTest {

    @Test
    fun presets_allValidColors_andUnique() {
        assertTrue(OverlayPalette.PRESETS.isNotEmpty())
        val names = OverlayPalette.PRESETS.map { it.first }
        val hexes = OverlayPalette.PRESETS.map { it.second.uppercase() }
        assertEquals(names.size, names.toSet().size)
        assertEquals(hexes.size, hexes.toSet().size)
        OverlayPalette.PRESETS.forEach { (_, hex) ->
            assertNotNull("非法颜色: $hex", AnswerRepository.parseColorInt(hex))
        }
        assertEquals(OverlayPalette.TRANSPARENT, OverlayPalette.PRESETS.first().second)
    }

    @Test
    fun lightPresets_areClassifiedLight_darkPresetsAreNot() {
        val lightCount = OverlayPalette.PRESETS.count { (_, hex) ->
            hex != OverlayPalette.TRANSPARENT &&
                OverlayPalette.isLight(AnswerRepository.parseColorInt(hex)!!)
        }
        // 浅蓝/浅绿/浅黄/浅粉/浅紫/浅灰 共 6 个
        assertEquals(6, lightCount)
        // 原有 7 个深色预设不应被误判为浅色
        listOf(
            "#E61A73E8", "#E6174EA6", "#E60FA958", "#E6E8710A",
            "#E67B1FA2", "#E6C62828", "#E6374A5B"
        ).forEach { hex ->
            assertFalse("$hex 不应判为浅色", OverlayPalette.isLight(AnswerRepository.parseColorInt(hex)!!))
        }
        listOf(
            "#E6E3F2FD", "#E6E8F5E9", "#E6FFF8E1", "#E6FCE4EC", "#E6F3E5F5", "#E6ECEFF1"
        ).forEach { hex ->
            assertTrue("$hex 应判为浅色", OverlayPalette.isLight(AnswerRepository.parseColorInt(hex)!!))
        }
    }

    @Test
    fun luminance_matchesPerceivedBrightness() {
        assertEquals(0, OverlayPalette.luminance(0xFF000000.toInt()))
        assertEquals(255, OverlayPalette.luminance(0xFFFFFFFF.toInt()))
        assertEquals(76, OverlayPalette.luminance(0xFFFF0000.toInt()))   // 0.299 × 255
        assertEquals(149, OverlayPalette.luminance(0xFF00FF00.toInt()))  // 0.587 × 255
        assertEquals(29, OverlayPalette.luminance(0xFF0000FF.toInt()))   // 0.114 × 255
        // alpha 不影响亮度判断
        assertEquals(
            OverlayPalette.luminance(0xFFE3F2FD.toInt()),
            OverlayPalette.luminance(0x80E3F2FD.toInt())
        )
    }

    @Test
    fun thresholdBoundary() {
        assertFalse(OverlayPalette.isLight(0xFF000000.toInt()))
        assertFalse(OverlayPalette.isLight(0xFF808080.toInt())) // 128
        assertTrue(OverlayPalette.isLight(0xFFB4B4B4.toInt())) // 180
        assertTrue(OverlayPalette.isLight(0xFFFFFFFF.toInt()))
    }
}
