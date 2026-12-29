package com.qweexam.app.data.repository

import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.db.AppSettingsKeys
import com.qweexam.app.data.db.QuestionEntity
import com.qweexam.app.service.AnswerMatcher
import com.qweexam.app.service.DoubleTapSettings
import com.qweexam.app.service.MatchResult
import com.qweexam.app.service.QuestionIndex

/**
 * 答题匹配仓库（v1.2 起支持匹配范围设置；v2.8 并发安全快照缓存）。
 * - all：合并所有题库查找（跨库同题不同答案 → 歧义提示）；
 * - specific：仅从指定题库查找。
 */
class AnswerRepository(private val db: AppDatabase) {

    /** 不可变题目索引快照：整体原子替换，避免并发读写非 volatile 字段产生可见性问题 */
    private class Snapshot(val key: String, val version: Long, val index: QuestionIndex)

    private data class MatchSettings(val mode: String, val bankId: Long?)

    @Volatile
    private var snapshot: Snapshot? = null

    /** 匹配范围：all / specific */
    suspend fun matchMode(): String =
        db.appSettingsDao().get(AppSettingsKeys.MATCH_MODE) ?: "all"

    suspend fun setMatchMode(mode: String) {
        db.appSettingsDao().put(AppSettingsKeys.MATCH_MODE, mode)
        settingsCache = null
    }

    suspend fun currentBankId(): Long? =
        db.appSettingsDao().get(AppSettingsKeys.CURRENT_BANK_ID)?.toLongOrNull()

    suspend fun setCurrentBank(bankId: Long) {
        db.appSettingsDao().put(AppSettingsKeys.CURRENT_BANK_ID, bankId.toString())
        invalidateCache()
    }

    /**
     * v2.9：匹配范围/当前题库内存缓存，避免每道题都查两次 Room（切题都在读设置是主要隐藏延迟之一）。
     * 写入设置或导入/删除题库时清空，保证与原行为一致。
     */
    private suspend fun loadSettings(): MatchSettings {
        settingsCache?.let { return it }
        val loaded = MatchSettings(matchMode(), currentBankId())
        settingsCache = loaded
        return loaded
    }

    /** 按当前设置加载题目缓存；版本变化（导入/删除题库）后自动重载 */
    private suspend fun ensureLoaded(): QuestionIndex {
        val settings = loadSettings()
        val key = if (settings.mode == "all") "all" else "bank:${settings.bankId}"
        val version = cacheVersion
        val cached = snapshot
        if (cached != null && cached.key == key && cached.version == version) {
            return cached.index
        }
        val questions = if (settings.mode == "all") {
            db.questionDao().getAll()
        } else {
            settings.bankId?.let { db.questionDao().getByBank(it) } ?: emptyList()
        }
        // 快照记录读取前的版本：若加载期间发生了失效，下次调用会因版本不一致而重载
        val index = QuestionIndex(questions)
        snapshot = Snapshot(key, version, index)
        return index
    }

    /** 题干 -> v1 答案（screenQtype 可选，缺省不影响匹配；isCancelled 供调用方快速切题时提前终止） */
    suspend fun match(
        stemText: String,
        screenQtype: String? = null,
        isCancelled: () -> Boolean = { false }
    ): MatchResult {
        val index = ensureLoaded()
        if (index.questions.isEmpty()) return MatchResult("请先导入题库", "miss", "none", null, null)
        return AnswerMatcher.match(stemText, index, screenQtype, isCancelled)
    }

    // ---------- 悬浮窗自定义设置（v1.5/v1.6） ----------

    companion object {
        const val DEFAULT_OVERLAY_BG = "#E61A73E8"

        /**
         * 全局题库数据版本（v2.8）：导入/删除题库时自增，所有 AnswerRepository 实例的快照随之失效。
         * 使用版本号而非布尔标记，避免"加载期间失效被覆盖"的竞态。
         */
        @Volatile
        private var cacheVersion = 0L

        /** 匹配范围/当前题库内存缓存（v2.9） */
        @Volatile
        private var settingsCache: MatchSettings? = null

        fun invalidateCache() {
            cacheVersion++
            settingsCache = null
        }

        private val DEFAULT_PALETTE = listOf("#E61A73E8", "#E6174EA6", "#E60FA958")

        /** 纯 Kotlin 十六进制颜色解析：#RRGGBB / #AARRGGBB → Int（无 Android 依赖，可单测） */
        fun parseColorInt(hex: String): Int? {
            var h = hex.trim().removePrefix("#")
            if (h.length == 6) h = "FF$h"
            if (h.length != 8) return null
            return h.toLongOrNull(16)?.toInt()
        }

        /** 解析逗号分隔的 #AARRGGBB 颜色列表（空/非法时回退默认色板）——纯函数可单测 */
        fun parseColorList(raw: String?): List<Int> {
            val parsed = raw
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.mapNotNull { parseColorInt(it) }
                ?: emptyList()
            return if (parsed.isEmpty()) DEFAULT_PALETTE.mapNotNull { parseColorInt(it) } else parsed
        }
    }

    /** 新题反馈方式：none / flash（高亮闪烁）/ color（背景色轮换） */
    suspend fun overlayFeedback(): String =
        db.appSettingsDao().get(AppSettingsKeys.OVERLAY_FEEDBACK) ?: "flash"

    suspend fun setOverlayFeedback(mode: String) =
        db.appSettingsDao().put(AppSettingsKeys.OVERLAY_FEEDBACK, mode)

    /** 轮换色板（解析后），兼容旧版单色设置 */
    suspend fun overlayColors(): List<Int> {
        val raw = db.appSettingsDao().get(AppSettingsKeys.OVERLAY_COLORS)
            ?: db.appSettingsDao().get(AppSettingsKeys.OVERLAY_BG_COLOR)
        return parseColorList(raw)
    }

    suspend fun setOverlayColors(hexList: List<String>) =
        db.appSettingsDao().put(AppSettingsKeys.OVERLAY_COLORS, hexList.joinToString(","))

    // ---------- 双击隐藏设置（v2.5） ----------

    suspend fun doubleTapSettings(): DoubleTapSettings {
        val dao = db.appSettingsDao()
        return DoubleTapSettings.parse(
            enabled = dao.get(AppSettingsKeys.DOUBLE_TAP_HIDE_ENABLED),
            interval = dao.get(AppSettingsKeys.DOUBLE_TAP_HIDE_INTERVAL_MS),
            tolerance = dao.get(AppSettingsKeys.DOUBLE_TAP_HIDE_TOLERANCE_DP),
            zones = dao.get(AppSettingsKeys.DOUBLE_TAP_HIDE_ZONES)
        )
    }

    suspend fun saveDoubleTapSettings(s: DoubleTapSettings) {
        val dao = db.appSettingsDao()
        dao.put(AppSettingsKeys.DOUBLE_TAP_HIDE_ENABLED, s.enabled.toString())
        dao.put(AppSettingsKeys.DOUBLE_TAP_HIDE_INTERVAL_MS, s.intervalMs.toString())
        dao.put(AppSettingsKeys.DOUBLE_TAP_HIDE_TOLERANCE_DP, s.toleranceDp.toString())
        dao.put(AppSettingsKeys.DOUBLE_TAP_HIDE_ZONES, s.zonesMask.toString())
    }

    /** 单元测试辅助：注入题目列表 */
    fun matchWith(questions: List<QuestionEntity>, stemText: String): MatchResult =
        AnswerMatcher.match(stemText, questions)
}
