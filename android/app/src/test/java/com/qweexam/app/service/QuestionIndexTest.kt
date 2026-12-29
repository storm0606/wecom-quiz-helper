package com.qweexam.app.service

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** 位并行 LCS 与经典 DP 的等价性校验（含 64 位边界/重复字符/无公共字符） */
class QuestionIndexTest {

    private fun dpLcs(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        val prev = IntArray(m + 1)
        val cur = IntArray(m + 1)
        for (i in 1..n) {
            for (j in 1..m) {
                cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            }
            System.arraycopy(cur, 0, prev, 0, m + 1)
            cur[0] = 0
        }
        return prev[m]
    }

    @Test
    fun bitParallelLcs_matchesDpRandom() {
        val alphabet = "车站运营安全服务人员行车值班室列车乘客".toCharArray()
        val rnd = Random(42)
        repeat(300) {
            val n = rnd.nextInt(1, 65)
            val m = rnd.nextInt(1, 65)
            val a = String(CharArray(n) { alphabet[rnd.nextInt(alphabet.size)] })
            val b = String(CharArray(m) { alphabet[rnd.nextInt(alphabet.size)] })
            val (chars, masks) = QuestionIndex.buildMaskTable(b)
            assertEquals("a=$a b=$b", dpLcs(a, b), QuestionIndex.lcsBit(a, chars, masks))
        }
    }

    @Test
    fun bitParallelLcs_pattern64Boundary() {
        val alphabet = "车站运营安全服务人员行车值班室列车乘客".toCharArray()
        val rnd = Random(7)
        val b = String(CharArray(64) { alphabet[rnd.nextInt(alphabet.size)] })
        val a = b.substring(0, 55) + "某" + b.substring(56)
        val (chars, masks) = QuestionIndex.buildMaskTable(b)
        assertEquals(64, b.length)
        assertEquals(dpLcs(a, b), QuestionIndex.lcsBit(a, chars, masks))
    }

    @Test
    fun bitParallelLcs_noCommon() {
        val (chars, masks) = QuestionIndex.buildMaskTable("车站运营")
        assertEquals(0, QuestionIndex.lcsBit("abcdef", chars, masks))
    }
}
