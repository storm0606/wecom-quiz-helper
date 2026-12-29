package com.qweexam.app.service

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.8 提取器回归：选项/答案 A–F 域 + 字母节点配对不再错位 */
class ScreenQuestionExtractorV28Test {

    private fun n(text: String, top: Int, height: Int = 40): ScreenNode =
        ScreenNode(text, Rect(0, top, 300, top + height))

    @Test
    fun optionsEAndF_supported() {
        val nodes = listOf(
            n("第7题", 0),
            n("下列关于行车组织的说法正确的是（）。", 50),
            n("A", 100), n("甲方案", 100),
            n("B", 140), n("乙方案", 140),
            n("C", 180), n("丙方案", 180),
            n("D", 220), n("丁方案", 220),
            n("E", 260), n("戊方案", 260),
            n("F", 300), n("己方案", 300),
            n("正确答案：EF", 340)
        )
        val blocks = ScreenQuestionExtractor.findQuizBlocks(nodes)
        assertEquals(1, blocks.size)
        val b = blocks[0]
        assertTrue(b.stem.contains("行车组织"))
        assertEquals("戊方案", b.options["E"])
        assertEquals("己方案", b.options["F"])
        assertEquals("EF", b.groundTruth)
    }

    @Test
    fun optionLetterWithoutText_doesNotStealNextOptionText() {
        // 字母 A 后面紧跟字母 B，再跟 B 的文字：不能把 B 的文字配给 A
        val nodes = listOf(
            n("第8题", 0),
            n("题干内容", 50),
            n("A", 100),
            n("B", 140), n("乙选项", 140),
            n("C", 180), n("丙选项", 180)
        )
        val b = ScreenQuestionExtractor.findQuizBlocks(nodes).single()
        assertEquals(null, b.options["A"])
        assertEquals("乙选项", b.options["B"])
        assertEquals("丙选项", b.options["C"])
    }

    @Test
    fun mergedOptionE_supported() {
        val nodes = listOf(
            n("第9题", 0),
            n("题干", 50),
            n("A.甲", 100),
            n("B.乙", 140),
            n("E.戊", 180)
        )
        val b = ScreenQuestionExtractor.findQuizBlocks(nodes).single()
        assertEquals("戊", b.options["E"])
    }

    @Test
    fun qtypeBeforeHeader_extracted() {
        val nodes = listOf(
            n("答题卡", 0),
            n("及格线：90%", 10),
            n("多选题", 20),
            n("第240题", 30),
            n("服务人员应（ ）。", 50)
        )
        val b = ScreenQuestionExtractor.findQuizBlocks(nodes).single()
        assertEquals("多选", b.qtype)
    }

    @Test
    fun qtypeInsideBlock_extracted() {
        val nodes = listOf(
            n("第10题", 0),
            n("单选题", 20),
            n("题干内容……", 50)
        )
        val b = ScreenQuestionExtractor.findQuizBlocks(nodes).single()
        assertEquals("单选", b.qtype)
    }

    @Test
    fun qtypeMissing_isNullAndDoesNotBreakExtraction() {
        // 企业微信改版后不再显示题型文字：qtype 为 null，题干/选项照常提取
        val nodes = listOf(
            n("第11题", 0),
            n("题干内容……", 50),
            n("A", 100), n("甲选项", 100),
            n("B", 140), n("乙选项", 140)
        )
        val b = ScreenQuestionExtractor.findQuizBlocks(nodes).single()
        assertEquals(null, b.qtype)
        assertTrue(b.stem.contains("题干内容"))
        assertEquals("甲选项", b.options["A"])
    }

    @Test
    fun qtypeLabelNotStolenFromPreviousQuestion() {
        // 上一题的“判断题”标签不能被下一题（无标签）误取；也不能当作题干
        val nodes = listOf(
            n("判断题", 0),
            n("第20题", 20),
            n("上一题题干", 50),
            n("第21题", 100),
            n("后续题干内容", 130)
        )
        val blocks = ScreenQuestionExtractor.findQuizBlocks(nodes)
        assertEquals(2, blocks.size)
        assertEquals("判断", blocks[0].qtype)
        assertEquals(null, blocks[1].qtype)
        assertTrue(blocks[1].stem.contains("后续题干内容"))
    }
}
