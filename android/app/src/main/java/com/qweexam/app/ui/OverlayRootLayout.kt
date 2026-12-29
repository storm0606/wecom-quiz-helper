package com.qweexam.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * 悬浮窗根布局（v2.7）。
 *
 * 所有触摸事件都不再下发给子 View，统一交给 AnswerOverlayService 挂在根布局上的 OnTouchListener 处理
 * （单指拖动 / 双指缩放 / 双击隐藏）。原因：答案 TextView 的滚动方式和可点击按钮会消费触摸事件，
 * 导致此前只有按住边框（根布局 padding）才能拖动悬浮窗。
 * 按钮（收起 / 关闭）的点击改由外层判定「按下后未移动即抬手」时调用 performClick 触发，不影响点按。
 */
class OverlayRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
}
