package com.qweexam.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.qweexam.app.BuildConfig
import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.parser.Normalizer
import com.qweexam.app.data.repository.AnswerRepository
import com.qweexam.app.ui.AnswerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 无障碍读题服务：监听企业微信（com.tencent.wework）答题页，
 * 提取题干 → 匹配题库 → 结果写入 AnswerStore（M4 悬浮窗订阅显示）。
 */
class QuizAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "QWeExam"
        private const val PACKAGE_WEWORK = "com.tencent.wework"
        /** 内容变更合并窗口：每次事件都重置，保证界面稳定后一定再提取一次（v2.8 不再丢事件） */
        private const val DEBOUNCE_MS = 450L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var repo: AnswerRepository? = null
    private var lastStemNorm = ""
    private var matchJob: Job? = null

    private val debounce = Runnable { handleScreen() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        repo = AnswerRepository(AppDatabase.get(this))
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "无障碍服务已连接（监听 $PACKAGE_WEWORK）")
        }
        AnswerStore.serviceConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != PACKAGE_WEWORK) return
        // v2.8：切题时事件密集，改为合并调度——重置 450ms 延时而非丢弃事件，
        // 避免最后一个内容变更事件被 400ms 限频丢掉后停留在旧题/中间态
        handler.removeCallbacks(debounce)
        handler.postDelayed(debounce, DEBOUNCE_MS)
    }

    override fun onInterrupt() {
        // 系统中断无障碍时调用
    }

    override fun onDestroy() {
        handler.removeCallbacks(debounce)
        scope.cancel()
        AnswerStore.serviceConnected.value = false
        super.onDestroy()
    }

    private fun handleScreen() {
        val root = rootInActiveWindow ?: return
        val nodes = mutableListOf<ScreenNode>()
        collectNodes(root, nodes)
        val blocks = ScreenQuestionExtractor.findQuizBlocks(nodes)
        if (blocks.isEmpty()) return
        // v2.8：跳过无题干的空题块（如导航/页脚残留的“第N题”），取第一个有题干的题块
        val block = blocks.firstOrNull { it.stem.isNotBlank() } ?: return
        val stemNorm = Normalizer.normalize(block.stem)
        if (stemNorm.isEmpty() || stemNorm == lastStemNorm) return
        lastStemNorm = stemNorm
        // 取消上一题的匹配任务：快速切题时避免旧题慢匹配（模糊）后到覆盖新题结果（v2.2 修复）
        matchJob?.cancel()
        matchJob = scope.launch {
            // 匹配（含模糊 LCS）放到后台线程，避免大题库合并时卡主线程（v1.7 修复）；
            // v2.8：传入取消检查，切题/服务销毁时模糊匹配可提前结束
            val result = withContext(Dispatchers.Default) {
                repo?.match(block.stem, block.qtype) { !isActive }
            } ?: return@launch
            val finalResult = ScreenAnswerFallback.merge(result, block)
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "题干[${block.header}]: ${block.stem.take(24)}... → ${finalResult.display} [${finalResult.status}]")
            }
            AnswerStore.publish(finalResult)
        }
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<ScreenNode>) {
        if (node == null) return
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                out.add(ScreenNode(text, rect))
            }
        }
        for (i in 0 until node.childCount) {
            collectNodes(node.getChild(i), out)
        }
    }
}
