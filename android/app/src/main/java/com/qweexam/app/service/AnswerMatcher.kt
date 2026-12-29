package com.qweexam.app.service

import com.qweexam.app.data.db.QuestionEntity
import com.qweexam.app.data.parser.Normalizer

/** 匹配结果 */
data class MatchResult(
    val display: String,
    val status: String,        // ok / warn / miss / ambiguous
    val mode: String,          // exact / contain / fuzzy / screen / none
    val bankAnswer: String?,
    val question: QuestionEntity?,
    val screenAnswer: String? = null   // 屏幕显示的正确答案（错题/回顾模式），兜底与交叉校验用
)

/**
 * 答案匹配器 —— 移植自原型 prototype/matcher.py。
 * 三级匹配：精确 → 包含（屏幕文本混入选项）→ 模糊（LCS 相似度 ≥0.78）。
 * v1 显示：只显示答案内容，不做屏幕 ABCD 定位。
 */
object AnswerMatcher {

    private const val RATIO_THRESHOLD = 0.78
    private val JUDGE_TRUE = setOf("正确", "对", "是", "√", "T", "TRUE")
    private val JUDGE_FALSE = setOf("错误", "错", "否", "×", "X", "F", "FALSE")

    fun optionsOf(q: QuestionEntity): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        listOf(
            "A" to q.optionA, "B" to q.optionB, "C" to q.optionC,
            "D" to q.optionD, "E" to q.optionE, "F" to q.optionF
        ).forEach { (k, v) ->
            if (!v.isNullOrBlank()) m[k] = v.trim()
        }
        return m
    }

    private fun judgeText(ans: String?): String {
        val a = (ans ?: "").trim().uppercase()
        return when {
            a in JUDGE_TRUE -> "正确"
            a in JUDGE_FALSE -> "错误"
            else -> (ans ?: "").trim()
        }
    }

    /** 判断题答案归一化：文字，或字母（如 A）→ 通过题库选项翻译成文字 */
    private fun judgeAnswerText(q: QuestionEntity): String {
        var t = judgeText(q.answer)
        if (t.length == 1 && t[0] in "ABCD") {
            val opt = optionsOf(q)[t]
            if (opt != null) t = judgeText(opt)
        }
        return t
    }

    /**
     * 有阈值剪枝的 LCS 相似度（v2.9）：
     * - 达到阈值才返回真实 ratio，否则返回 null；
     * - 逐行计算时若 `当前 LCS + 剩余行数 < 所需最小 LCS` 提前退出，避免整表 O(n*m)。
     */
    private fun lcsRatioBounded(a: String, b: String): Double? {
        val n = a.length
        val m = b.length
        if (n == 0 || m == 0) return null
        val minLcs = kotlin.math.ceil(RATIO_THRESHOLD * (n + m) / 2.0 - 1e-9).toInt()
        if (minOf(n, m) < minLcs) return null
        var prev = IntArray(m + 1)
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            val ai = a[i - 1]
            for (j in 1..m) {
                cur[j] = if (ai == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            }
            val tmp = prev
            prev = cur
            cur = tmp
            cur[0] = 0
            // 剩余 (n - i) 行最多再增加 n - i 个匹配，已不可能达标则提前结束
            if (prev[m] + (n - i) < minLcs) return null
        }
        val lcs = prev[m]
        if (lcs < minLcs) return null
        return 2.0 * lcs / (n + m)
    }

    private fun cancelledResult() = MatchResult("未命中题库（可尝试补题库或 OCR 兜底）", "miss", "none", null, null)

    /**
     * 题型软过滤（v2.9）：屏幕识别到题型时优先同题型候选；
     * 过滤后为空（题库题型缺失/写错，或屏幕题型改版没读到时）自动回退全量候选，
     * 保证题型信息永远只是“锦上添花”，不会导致可用性下降。
     */
    private fun preferType(cands: List<QuestionEntity>, screenQtype: String?): List<QuestionEntity> {
        if (screenQtype.isNullOrBlank()) return cands
        val same = cands.filter { it.qtype == screenQtype }
        return same.ifEmpty { cands }
    }

    /** 兼容旧调用：内部按题目列表临时建索引（生产路径用 AnswerRepository 缓存的 QuestionIndex 重载） */
    fun match(
        stemText: String,
        questions: List<QuestionEntity>,
        screenQtype: String? = null,
        isCancelled: () -> Boolean = { false }
    ): MatchResult = match(stemText, QuestionIndex(questions), screenQtype, isCancelled)

    /**
     * 匹配并生成 v1 显示答案（isCancelled 为 true 时提前结束，避免切题后旧任务空耗 CPU）。
     * v2.9：精确走哈希索引；包含只扫首字符候选桶；模糊先字符集合上界过滤再阈值剪枝 LCS。
     */
    fun match(
        stemText: String,
        index: QuestionIndex,
        screenQtype: String? = null,
        isCancelled: () -> Boolean = { false }
    ): MatchResult {
        val ns = Normalizer.normalize(stemText)
        if (ns.isEmpty()) return MatchResult("未命中题库", "miss", "none", null, null)
        val questions = index.questions

        // 1) 精确：哈希索引 O(1)
        val exact = index.exactCandidates(ns)
        if (exact.isNotEmpty()) return resolve(preferType(exact, screenQtype), "exact")

        // 2) 包含：
        //    - 前缀匹配：屏幕文本以题库题干开头（题干后混入选项文字），强信号；不限题干长度，
        //      修复短题干（如“服务人员应”5 字）被 >=6 门槛排除后误命中他题的问题；
        //    - 普通子串：屏幕文本中间包含完整题干（保留原 >=6 门槛）。
        val prefix = ArrayList<QuestionEntity>()
        val inner = ArrayList<QuestionEntity>()
        val candidates = index.containCandidates(ns)
        for ((i, q) in candidates.withIndex()) {
            if (i and 63 == 0 && isCancelled()) return cancelledResult()
            val sn = q.stemNorm
            if (sn.isEmpty()) continue
            if (ns.startsWith(sn)) {
                prefix.add(q)
            } else if (sn.length >= 6 && ns.contains(sn)) {
                inner.add(q)
            }
        }
        if (prefix.isNotEmpty() || inner.isNotEmpty()) {
            // 先按屏幕题型软过滤（过滤为空回退全量），再优先前缀候选，最后按题干长度降序
            val chosen = preferType(prefix + inner, screenQtype)
            val prefixChosen = chosen.filter { it in prefix }
            val ordered = (if (prefixChosen.isNotEmpty()) prefixChosen else chosen)
                .sortedByDescending { it.stemNorm.length }
            return resolve(ordered, "contain")
        }

        // 3) 模糊：必要条件长度界 → 桶交集上界剪枝 → 位并行 LCS（超长题干回退阈值剪枝 DP）
        //    必要条件：LCS ≤ min(n,m) 且 2*LCS/(n+m) ≥ RATIO ⇒ 2*min/(n+m) ≥ RATIO
        val nsLen = ns.length
        val sketch = index.buildSketch(ns)
        var queryMask: Pair<CharArray, LongArray>? = null
        val fuzzy = ArrayList<Pair<QuestionEntity, Double>>()
        for ((i, q) in questions.withIndex()) {
            if (i and 31 == 0 && isCancelled()) return cancelledResult()
            val len = q.stemNorm.length
            if (len == 0) continue
            val minLen = minOf(len, nsLen)
            val total = len + nsLen
            if (2.0 * minLen + 1e-9 < RATIO_THRESHOLD * total) continue
            val minLcs = kotlin.math.ceil(RATIO_THRESHOLD * total / 2.0 - 1e-9).toInt()
            if (!index.passesBucketBound(i, sketch, minLcs)) continue
            val lcs: Int
            val docBits = index.lcsDocBit(i, ns)
            if (docBits != null) {
                lcs = docBits
            } else if (nsLen <= 64) {
                // 题干超长（>64）：改用屏幕文本（≤64）做 bitmask 模式
                val table = queryMask ?: QuestionIndex.buildMaskTable(ns).also { queryMask = it }
                lcs = QuestionIndex.lcsBit(q.stemNorm, table.first, table.second)
            } else {
                val ratio = lcsRatioBounded(ns, q.stemNorm) ?: continue
                if (ratio >= RATIO_THRESHOLD) fuzzy.add(q to ratio)
                continue
            }
            val ratio = 2.0 * lcs / total
            if (ratio >= RATIO_THRESHOLD) fuzzy.add(q to ratio)
        }
        if (fuzzy.isNotEmpty()) {
            fuzzy.sortByDescending { it.second }
            return resolve(preferType(fuzzy.map { it.first }, screenQtype), "fuzzy")
        }

        return cancelledResult()
    }

    private fun resolve(cands: List<QuestionEntity>, mode: String): MatchResult {
        if (cands.map { it.answer }.distinct().size > 1) {
            val detail = cands.take(5).joinToString("；") { "${it.seq}号 → ${it.answer}" }
            return MatchResult("有歧义，请人工判断：$detail", "ambiguous", mode, null, cands.first())
        }
        val q = cands.first()
        return MatchResult(v1Display(q), "ok", mode, q.answer, q)
    }

    /** v1：只显示答案内容（单选选项文字 / 多选编号文字 / 判断 / 简答） */
    fun v1Display(q: QuestionEntity): String {
        val opts = optionsOf(q)
        return when (q.qtype) {
            "单选" -> opts[q.answer] ?: q.answer
            "多选" -> {
                val letters = q.answer.filter { it in "ABCDEF" }
                val texts = letters.mapNotNull { opts[it.toString()]?.trim()?.takeIf { t -> t.isNotEmpty() } }
                // v2.8：选项文字缺失时不显示残缺答案（避免只显示部分选项误导作答），回退原始字母
                if (letters.isNotEmpty() && texts.size == letters.length) {
                    val shown = mutableListOf<String>()
                    for (t in texts) {
                        shown.add(
                            if (t.firstOrNull()?.isDigit() == true) t else "${shown.size + 1}.$t"
                        )
                    }
                    shown.joinToString(" ")
                } else {
                    q.answer
                }
            }
            "判断" -> judgeAnswerText(q)
            else -> q.answer.ifEmpty { "（题库无答案）" }
        }
    }
}
