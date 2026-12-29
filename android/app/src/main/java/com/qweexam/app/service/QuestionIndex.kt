package com.qweexam.app.service

import com.qweexam.app.data.db.QuestionEntity

/**
 * v2.9 性能优化：题库快照索引（加载题库时构建一次，切题匹配复用）。
 * - exact：stemNorm -> 题目列表，精确匹配 O(1)，不再全表扫描；
 * - byFirstChar：按题干首字符倒排，包含匹配只扫屏幕文本中出现过的首字符桶；
 * - charSets：每题去重排序字符集，模糊匹配前用 LCS 上界剪枝，避免无谓的 O(n*m) DP。
 */
class QuestionIndex(val questions: List<QuestionEntity>) {

    val exact: Map<String, List<QuestionEntity>> = questions.groupBy { it.stemNorm }

    /** 题干前两字（bigram）倒排：包含匹配要求题干前两字必出现在屏幕文本中 */
    private val byPrefix2: Map<Long, IntArray>
    /** 归一化后仅 1 个字的极短题干（极少见），单独兜底 */
    private val singleCharQuestions: List<Pair<Char, QuestionEntity>>
    private val charSets: Array<CharArray>

    init {
        val buckets = HashMap<Long, MutableList<Int>>()
        val singles = ArrayList<Pair<Char, QuestionEntity>>()
        val sets = Array(questions.size) { EMPTY_CHARS }
        for ((i, q) in questions.withIndex()) {
            val s = q.stemNorm
            if (s.isNotEmpty()) {
                if (s.length >= 2) {
                    buckets.getOrPut(bigramKey(s[0], s[1])) { ArrayList() }.add(i)
                } else {
                    singles.add(s[0] to q)
                }
                sets[i] = s.toCharArray().sorted().toCharArray()
            }
        }
        byPrefix2 = buckets.mapValues { it.value.toIntArray() }
        singleCharQuestions = singles
        charSets = sets
    }

    private fun bigramKey(a: Char, b: Char): Long = (a.code.toLong() shl 16) or b.code.toLong()

    fun exactCandidates(ns: String): List<QuestionEntity> = exact[ns].orEmpty()

    /**
     * 包含/前缀匹配候选：题库题干若出现在屏幕文本中，其前两个字（bigram）必然也出现在屏幕文本里。
     * 按屏幕文本出现过的 bigram 取倒排桶并去重；只缩小候选，不改变匹配语义。
     */
    fun containCandidates(ns: String): List<QuestionEntity> {
        if (ns.isEmpty()) return emptyList()
        val seen = BooleanArray(questions.size)
        val out = ArrayList<QuestionEntity>()
        if (ns.length >= 2) {
            val seenKeys = HashSet<Long>()
            for (i in 0 until ns.length - 1) {
                val key = bigramKey(ns[i], ns[i + 1])
                if (!seenKeys.add(key)) continue
                val idxs = byPrefix2[key] ?: continue
                for (idx in idxs) {
                    if (!seen[idx]) {
                        seen[idx] = true
                        out.add(questions[idx])
                    }
                }
            }
        }
        // 1 字题干兜底（数量通常为 0）
        if (singleCharQuestions.isNotEmpty()) {
            for ((ch, q) in singleCharQuestions) {
                if (ns.indexOf(ch) >= 0 && !out.contains(q)) out.add(q)
            }
        }
        return out
    }

    /**
     * 模糊匹配前置上界：两串字符多重集交集大小 ≥ LCS 长度，
     * 若 2*交集/(lenA+lenB) < threshold，则 LCS 相似度必不达标，可安全跳过 DP。
     */
    fun passesCharBound(idx: Int, nsChars: CharArray, nsLen: Int, threshold: Double): Boolean {
        val b = charSets[idx]
        if (b.isEmpty()) return false
        var i = 0
        var j = 0
        var common = 0
        while (i < nsChars.size && j < b.size) {
            val x = nsChars[i]
            val y = b[j]
            when {
                x == y -> { common++; i++; j++ }
                x < y -> i++
                else -> j++
            }
        }
        val total = nsLen + questions[idx].stemNorm.length
        return total > 0 && 2.0 * common / total >= threshold
    }

    private companion object {
        val EMPTY_CHARS = CharArray(0)
    }
}
