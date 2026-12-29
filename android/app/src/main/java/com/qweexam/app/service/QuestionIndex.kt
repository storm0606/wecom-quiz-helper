package com.qweexam.app.service

import com.qweexam.app.data.db.QuestionEntity

/**
 * v2.9 性能优化：题库快照索引（加载题库时构建一次，切题匹配复用）。
 * - exact：stemNorm -> 题目列表，精确匹配 O(1)；
 * - byPrefix2：题干前两字（bigram）倒排，包含匹配只扫屏幕文本里出现过的 bigram 桶；
 * - bucketCounts：字符哈希分桶计数，模糊匹配前用“桶交集上界”快速剪枝（64 桶 + 提前结束），
 *   替代逐题排序字符集归并（原实现 227 个候选就吃掉了模糊路径大部分时间）。
 */
class QuestionIndex(val questions: List<QuestionEntity>) {

    val exact: Map<String, List<QuestionEntity>> = questions.groupBy { it.stemNorm }

    /** 题干前两字（bigram）倒排：包含匹配要求题干前两字必出现在屏幕文本中 */
    private val byPrefix2: Map<Long, IntArray>
    /** 归一化后仅 1 个字的极短题干（极少见），单独兜底 */
    private val singleCharQuestions: List<Pair<Char, QuestionEntity>>
    /** 每题的字符哈希桶计数（长度 BUCKETS）；桶交集 ≥ 真实字符多重集交集 ≥ LCS，可安全做上界 */
    private val bucketCounts: Array<IntArray>
    /** 题干长度 ≤64 时的字符位掩码表（位并行 LCS 用），超长题干为 null */
    private val docChars: Array<CharArray?>
    private val docMasks: Array<LongArray?>

    init {
        val buckets = HashMap<Long, MutableList<Int>>()
        val singles = ArrayList<Pair<Char, QuestionEntity>>()
        val counts = Array(questions.size) { EMPTY_COUNTS.copyOf() }
        val chars = arrayOfNulls<CharArray>(questions.size)
        val masks = arrayOfNulls<LongArray>(questions.size)
        for ((i, q) in questions.withIndex()) {
            val s = q.stemNorm
            if (s.isNotEmpty()) {
                if (s.length >= 2) {
                    buckets.getOrPut(bigramKey(s[0], s[1])) { ArrayList() }.add(i)
                } else {
                    singles.add(s[0] to q)
                }
                val c = counts[i]
                for (ch in s) c[bucketOf(ch)]++
                if (s.length <= MAX_BIT_LEN) {
                    val table = buildMaskTable(s)
                    chars[i] = table.first
                    masks[i] = table.second
                }
            }
        }
        byPrefix2 = buckets.mapValues { it.value.toIntArray() }
        singleCharQuestions = singles
        bucketCounts = counts
        docChars = chars
        docMasks = masks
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

    /** 一次匹配只构建一次：屏幕文本的桶计数（仅保留非零桶，通常 ~15-25 个） */
    class BucketSketch internal constructor(
        val indices: IntArray,
        val counts: IntArray,
        val total: Int
    )

    fun buildSketch(s: String): BucketSketch {
        val tmp = IntArray(BUCKETS)
        for (ch in s) tmp[bucketOf(ch)]++
        var nz = 0
        for (c in tmp) if (c > 0) nz++
        val idx = IntArray(nz)
        val cnt = IntArray(nz)
        var k = 0
        for (b in 0 until BUCKETS) {
            if (tmp[b] > 0) {
                idx[k] = b
                cnt[k] = tmp[b]
                k++
            }
        }
        return BucketSketch(idx, cnt, s.length)
    }

    /**
     * 模糊匹配前置上界：桶交集（sum_b min(q_b, doc_b)）≥ 真实字符多重集交集 ≥ LCS。
     * 用 minLcs 提前判定：达到即放行去算 LCS；剩余数量已不可能达标则立即淘汰。
     * 哈希碰撞只会让上界偏大（不漏召回），不影响正确性。
     */
    fun passesBucketBound(docIdx: Int, sketch: BucketSketch, minLcs: Int): Boolean {
        if (minLcs <= 0) return true
        val doc = bucketCounts[docIdx]
        var common = 0
        var remaining = sketch.total
        val idx = sketch.indices
        val cnt = sketch.counts
        for (k in idx.indices) {
            val qc = cnt[k]
            remaining -= qc
            val dc = doc[idx[k]]
            common += if (qc < dc) qc else dc
            if (common >= minLcs) return true
            if (common + remaining < minLcs) return false
        }
        return common >= minLcs
    }

    /**
     * 位并行 LCS（Hyyrö）：以本题干为 bitmask 模式（长度 ≤64），扫描屏幕文本 O(len(query))。
     * 题干超长（>64）返回 null，由调用方换用查询做模式或回退 DP。
     */
    fun lcsDocBit(docIdx: Int, query: CharSequence): Int? {
        val chars = docChars[docIdx] ?: return null
        val masks = docMasks[docIdx] ?: return null
        return lcsBit(query, chars, masks)
    }

    companion object {
        private const val BUCKETS = 64
        private const val MAX_BIT_LEN = 64
        private val EMPTY_COUNTS = IntArray(BUCKETS)

        /** 字符 -> 桶（取乘法哈希高 6 位，CJK 码点连续分布也能打散） */
        private fun bucketOf(c: Char): Int =
            ((c.code * 0x9E3779B1.toInt()) ushr 26) and (BUCKETS - 1)

        /** 为模式串构建去重排序字符表 + 每个字符出现位置的 bitmask（仅长度 ≤64 使用） */
        fun buildMaskTable(pattern: String): Pair<CharArray, LongArray> {
            val sorted = pattern.toCharArray().sorted()
            val unique = if (sorted.isEmpty()) CharArray(0) else {
                val u = CharArray(sorted.size)
                var n = 0
                for (c in sorted) {
                    if (n == 0 || u[n - 1] != c) u[n++] = c
                }
                u.copyOf(n)
            }
            val masks = LongArray(unique.size)
            for (i in pattern.indices) {
                val pos = java.util.Arrays.binarySearch(unique, pattern[i])
                masks[pos] = masks[pos] or (1L shl i)
            }
            return unique to masks
        }

        /** 位并行 LCS 长度：模式串长度必须 ≤64（否则高位会溢出，调用方应回退） */
        fun lcsBit(iter: CharSequence, patternChars: CharArray, patternMasks: LongArray): Int {
            var s = 0L
            for (ch in iter) {
                val pos = java.util.Arrays.binarySearch(patternChars, ch)
                val match = if (pos >= 0) patternMasks[pos] else 0L
                val x = match or s
                val y = (s shl 1) or 1L
                s = x and (x - y).inv()
            }
            return java.lang.Long.bitCount(s)
        }
    }
}
