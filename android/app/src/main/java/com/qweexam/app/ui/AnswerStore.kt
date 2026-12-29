package com.qweexam.app.ui

import com.qweexam.app.service.DoubleTapSettings
import com.qweexam.app.service.MatchResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 答案结果桥：无障碍服务（M3）写入，悬浮窗（M4）订阅显示。
 */
object AnswerStore {
    val serviceConnected = MutableStateFlow(false)
    val overlayRunning = MutableStateFlow(false)

    /** 双击隐藏设置（v2.5）：设置弹窗保存后写入，悬浮窗服务实时收集生效 */
    val doubleTapSettings = MutableStateFlow(DoubleTapSettings())

    /** 悬浮窗外观设置变更计数（v2.5）：设置保存后自增，服务立即重应用背景色（含无色） */
    val overlaySettingsTick = MutableStateFlow(0)

    private val _lastResult = MutableStateFlow<MatchResult?>(null)
    val lastResult: StateFlow<MatchResult?> = _lastResult

    /** 无障碍服务发布匹配结果（悬浮窗订阅显示） */
    fun publish(result: MatchResult) {
        _lastResult.value = result
    }
}
