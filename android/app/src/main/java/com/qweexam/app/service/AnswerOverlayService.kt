package com.qweexam.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import com.qweexam.app.R
import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.repository.AnswerRepository
import com.qweexam.app.ui.AnswerStore
import com.qweexam.app.ui.OverlayTextFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 悬浮窗服务（M4）：订阅 AnswerStore（M3 匹配结果），悬浮窗实时显示答案。
 * 支持拖动、收起/展开、关闭；前台服务（specialUse）常驻。
 * v2.5：快速双击隐藏（窗口内 / 屏幕任意位置），隐藏态缩成 1px 透明接收窗，再双击或点通知按钮恢复；
 *       双指缩放时窗口与文字一同缩放。
 */
class AnswerOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "overlay"
        private const val NOTIF_ID = 1001
        private const val HIDDEN_SIZE_PX = 1
        private const val MIN_SCALE = 0.8f
        private const val MAX_SCALE = 2.5f

        /** 通知栏「显示/隐藏悬浮窗」按钮 */
        const val ACTION_TOGGLE_HIDDEN = "com.qweexam.app.action.TOGGLE_HIDDEN"
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var collapsed = false
    private var repo: AnswerRepository? = null

    /** 缩放（v1.1：双指捏合，0.8x–2.5x；v2.5 起窗口与文字一同缩放） */
    private var scaleFactor = 1.0f
    private var scaleDetector: ScaleGestureDetector? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null
    private var firstUpdate = true
    private var rotationIndex = 0
    private var lastPaletteKey: String? = null
    private var lastRendered: MatchResult? = null

    // ---------- v2.5 双击隐藏 ----------
    private var config = DoubleTapSettings()
    private val doubleTapDetector = DoubleTapDetector()
    private var hidden = false
    private var savedX = 16
    private var savedY = 200
    private var pendingWhileHidden = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, buildNotification())
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        repo = AnswerRepository(AppDatabase.get(this))
        showOverlay()
        collectJob = scope.launch {
            AnswerStore.lastResult.collectLatest { result ->
                updateOverlay(result)
            }
        }
        // 双击隐藏设置实时生效（设置弹窗保存 → AnswerStore 更新）
        scope.launch {
            AnswerStore.doubleTapSettings.collect { applyConfig(it) }
        }
        // 外观设置（背景色/反馈）保存后立即重应用背景色，无需等下一题
        scope.launch {
            AnswerStore.overlaySettingsTick.collect { refreshOverlayStyle() }
        }
        // 启动时从数据库载入设置（服务先于设置页启动 / 进程重建时）
        scope.launch {
            repo?.doubleTapSettings()?.let { loaded ->
                if (AnswerStore.doubleTapSettings.value != loaded) {
                    AnswerStore.doubleTapSettings.value = loaded
                } else {
                    applyConfig(loaded)
                }
            }
        }
        AnswerStore.overlayRunning.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE_HIDDEN) {
            toggleHidden()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        collectJob?.cancel()
        scope.cancel()
        overlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlayView = null
        hidden = false
        AnswerStore.overlayRunning.value = false
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
        val toggleLabel = getString(
            if (hidden) R.string.overlay_notification_show else R.string.overlay_notification_hide
        )
        val text = getString(
            if (hidden) R.string.overlay_notification_hidden_text
            else R.string.overlay_notification_text
        )
        val toggleIntent = Intent(this, AnswerOverlayService::class.java)
            .setAction(ACTION_TOGGLE_HIDDEN)
        val togglePi = PendingIntent.getForegroundService(
            this,
            0,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_view),
            toggleLabel,
            togglePi
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            // 点击通知卡片本身也切换隐藏/显示（部分 ROM 折叠态不展示动作按钮时的可靠兜底）
            .setContentIntent(togglePi)
            // 展开后显示操作提示与「隐藏/显示悬浮窗」按钮（部分 ROM 需通知可展开才显示动作）
            .setStyle(
                Notification.BigTextStyle().bigText(
                    text + "\n" + getString(R.string.overlay_notification_expand_hint)
                )
            )
            .addAction(toggleAction)
            .build()
    }

    private fun updateNotification() {
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIF_ID, buildNotification())
        }
    }

    private fun showOverlay() {
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_answer, null)
        // FLAG_WATCH_OUTSIDE_TOUCH + FLAG_NOT_TOUCH_MODAL：窗口外触摸以 ACTION_OUTSIDE 通知本窗口，
        // 不拦截底层企业微信的点击（v2.5 全屏任意位置双击隐藏）
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 16
        lp.y = 200
        try {
            windowManager.addView(view, lp)
        } catch (e: Exception) {
            stopSelf()
            return
        }
        overlayView = view
        params = lp
        view.findViewById<TextView>(R.id.tvMeta).let {
            it.visibility = if (it.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        view.findViewById<TextView>(R.id.btnClose).setOnClickListener { stopSelf() }
        view.findViewById<TextView>(R.id.btnCollapse).setOnClickListener {
            collapsed = !collapsed
            val tvAnswer = view.findViewById<TextView>(R.id.tvAnswer)
            val tvMeta = view.findViewById<TextView>(R.id.tvMeta)
            tvAnswer.visibility = if (collapsed) View.GONE else View.VISIBLE
            // 辅助文字为空时不占高度，窗口只贴合实际显示的文字
            tvMeta.visibility = if (collapsed || tvMeta.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            view.findViewById<TextView>(R.id.btnCollapse).text =
                getString(if (collapsed) R.string.overlay_expand else R.string.overlay_collapse)
            updateWindowSize(view)
        }

        // 双指缩放
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                applyScale(view)
                view.post { clampPosition(view) }
                return true
            }
        })

        // 拖动（单指）+ 双击隐藏判定（v2.5）
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var dragScreenW = 0
        var dragScreenH = 0
        var suppressDrag = false
        // v2.7：按钮（收起/关闭）按下时的待点击目标 —— 子 View 不再接收触摸，抬手未移动时由这里触发点击
        var pendingClick: View? = null
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        view.setOnTouchListener { v, event ->
            val action = event.actionMasked
            // ACTION_OUTSIDE 是窗口外触摸，不参与缩放手势
            if (action != MotionEvent.ACTION_OUTSIDE) {
                scaleDetector?.onTouchEvent(event)
            }
            when (action) {
                // 窗口外触摸（FLAG_WATCH_OUTSIDE_TOUCH）：只有第一次按下的坐标，用于全屏双击判定
                MotionEvent.ACTION_OUTSIDE -> {
                    if (config.enabled && detectDoubleTap(event.rawX, event.rawY)) {
                        toggleHidden()
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    doubleTapDetector.reset()
                    pendingClick = null
                    true
                }
                MotionEvent.ACTION_DOWN -> {
                    // v2.7：按下位置先记为「可能的按钮点击」；按住任意位置（含答案文字/按钮）都可拖动
                    pendingClick = buttonAt(v, event.rawX, event.rawY)
                    if (pendingClick != null) {
                        // 按钮区不参与双击隐藏判定，避免连点「收起」被误判为双击隐藏
                        doubleTapDetector.reset()
                        suppressDrag = false
                    } else if (config.enabled && detectDoubleTap(event.rawX, event.rawY)) {
                        // 双击命中：忽略本次手势剩余事件，避免隐藏/恢复时误拖动
                        suppressDrag = true
                        toggleHidden()
                    } else {
                        suppressDrag = false
                    }
                    initialX = lp.x
                    initialY = lp.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    val (sw, sh) = screenSize()
                    dragScreenW = sw
                    dragScreenH = sh
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (scaleDetector?.isInProgress == true || suppressDrag) {
                        true
                    } else {
                        // 超过触摸阈值才算拖动；未超过时不移动窗口、也不取消按钮点击
                        val moved = abs(event.rawX - touchStartX) > touchSlop ||
                            abs(event.rawY - touchStartY) > touchSlop
                        if (!moved) {
                            true
                        } else {
                            // 明显移动（拖动）后清空双击第一击与待点击按钮，避免拖完再点被凑成双击/误点按钮
                            doubleTapDetector.reset()
                            pendingClick = null
                            var nx = initialX + (event.rawX - touchStartX).toInt()
                            var ny = initialY + (event.rawY - touchStartY).toInt()
                            val w = if (v.width > 0) v.width else 200
                            val h = if (v.height > 0) v.height else 200
                            nx = nx.coerceIn(0, (dragScreenW - w).coerceAtLeast(0))
                            ny = ny.coerceIn(0, (dragScreenH - h).coerceAtLeast(0))
                            lp.x = nx
                            lp.y = ny
                            runCatching { windowManager.updateViewLayout(v, lp) }
                            true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (action == MotionEvent.ACTION_UP && !suppressDrag &&
                        scaleDetector?.isInProgress != true
                    ) {
                        val target = pendingClick
                        if (target != null &&
                            abs(event.rawX - touchStartX) <= touchSlop &&
                            abs(event.rawY - touchStartY) <= touchSlop
                        ) {
                            // 按下未移动即抬手：按点按处理（收起/关闭按钮）
                            target.performClick()
                        }
                    }
                    pendingClick = null
                    suppressDrag = false
                    true
                }
                else -> false
            }
        }

        // 首次显示（读设置应用背景色）
        scope.launch { updateOverlay(AnswerStore.lastResult.value) }
        applyScale(view)
        view.post { clampPosition(view) }
    }

    /** 判断触摸点（屏幕坐标）是否落在「收起/关闭」按钮上（热区外扩 6dp 方便点按） */
    private fun buttonAt(root: View, rawX: Float, rawY: Float): View? {
        val loc = IntArray(2)
        val slop = dpF(6f).toFloat()
        for (id in intArrayOf(R.id.btnCollapse, R.id.btnClose)) {
            val b = root.findViewById<View>(id) ?: continue
            if (b.visibility != View.VISIBLE) continue
            b.getLocationOnScreen(loc)
            if (rawX >= loc[0] - slop && rawX <= loc[0] + b.width + slop &&
                rawY >= loc[1] - slop && rawY <= loc[1] + b.height + slop
            ) {
                return b
            }
        }
        return null
    }

    // ---------- v2.5 双击隐藏 / 恢复 ----------

    private fun applyConfig(settings: DoubleTapSettings) {
        config = settings
        doubleTapDetector.intervalMs = settings.intervalMs
        doubleTapDetector.tolerancePx = settings.toleranceDp * resources.displayMetrics.density
        doubleTapDetector.zoneMask = settings.zonesMask
        doubleTapDetector.reset()
        // 关闭开关时若正处于隐藏态，自动恢复显示（避免用户无法用双击恢复）
        if (!settings.enabled && hidden) {
            showOverlayFromHidden()
        }
    }

    private fun detectDoubleTap(x: Float, y: Float): Boolean {
        val (sw, sh) = screenSize()
        return doubleTapDetector.onTouchDown(x, y, SystemClock.uptimeMillis(), sw, sh)
    }

    private fun toggleHidden() {
        if (hidden) showOverlayFromHidden() else hideOverlay()
    }

    /** 隐藏：保留窗口但缩成 1px 透明（不销毁服务、继续读题匹配），仍能收 ACTION_OUTSIDE 以支持再双击恢复 */
    private fun hideOverlay() {
        if (hidden) return
        val view = overlayView ?: return
        val lp = params ?: return
        savedX = lp.x
        savedY = lp.y
        val oldW = lp.width
        val oldH = lp.height
        hidden = true
        pendingWhileHidden = false
        try {
            view.animate().cancel()
            view.alpha = 0f
            lp.width = HIDDEN_SIZE_PX
            lp.height = HIDDEN_SIZE_PX
            lp.x = 0
            lp.y = 0
            windowManager.updateViewLayout(view, lp)
        } catch (e: Exception) {
            hidden = false
            view.alpha = 1f
            lp.width = oldW
            lp.height = oldH
            lp.x = savedX
            lp.y = savedY
            runCatching { windowManager.updateViewLayout(view, lp) }
            return
        }
        updateNotification()
    }

    /** 恢复显示：还原尺寸与隐藏前位置，隐藏期间有新答案则立即补渲染（不闪烁/不轮换） */
    private fun showOverlayFromHidden() {
        if (!hidden) return
        val view = overlayView ?: return
        val lp = params ?: return
        hidden = false
        view.alpha = 1f
        lp.width = computeWindowWidth(view)
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.x = savedX
        lp.y = savedY
        runCatching { windowManager.updateViewLayout(view, lp) }
        view.post { clampPosition(view) }
        if (pendingWhileHidden) {
            pendingWhileHidden = false
            scope.launch { updateOverlay(AnswerStore.lastResult.value, force = true) }
        }
        updateNotification()
    }

    // ---------- 外观设置缓存（v2.8：避免每次答案更新都查库） ----------

    private var cachedFeedback: String = "flash"
    private var cachedPalette: List<Int> = emptyList()
    private var styleLoaded = false

    private suspend fun loadStyle() {
        val feedback = repo?.overlayFeedback() ?: "flash"
        val colors = repo?.overlayColors() ?: emptyList()
        val paletteKey = colors.joinToString(",")
        if (paletteKey != lastPaletteKey) {
            rotationIndex = 0
            lastPaletteKey = paletteKey
        }
        cachedFeedback = feedback
        cachedPalette = colors
        styleLoaded = true
    }

    private suspend fun ensureStyle() {
        if (!styleLoaded) loadStyle()
    }

    /** 设置变更后立即重应用当前背景色（含无色透明；不闪烁、不轮换） */
    private fun refreshOverlayStyle() {
        val view = overlayView ?: return
        scope.launch {
            loadStyle()
            val bgColor = cachedPalette.firstOrNull()
                ?: android.graphics.Color.parseColor(AnswerRepository.DEFAULT_OVERLAY_BG)
            applyBgColor(view, bgColor)
        }
    }

    private suspend fun updateOverlay(result: MatchResult?, force: Boolean = false) {
        // 同一结果不重复渲染（v1.7：避免启动时 showOverlay 与 collectLatest 对旧结果双更新导致误闪/误轮换）
        if (!force && result === lastRendered) return
        // 隐藏态：不更新界面，只记录有更新，恢复时显示最新答案（隐藏期间继续读题匹配）
        if (hidden) {
            if (result !== lastRendered) pendingWhileHidden = true
            lastRendered = result
            firstUpdate = false
            return
        }
        val view = overlayView ?: return
        // 读取用户自定义设置（反馈方式 + 轮换色板）；v2.8：缓存，仅在服务启动/设置保存后刷新
        ensureStyle()
        // 恢复补渲染是独立协程：读取设置期间若已有更新结果，交给 collectLatest 渲染，避免旧结果覆盖新结果
        if (force && AnswerStore.lastResult.value !== result) return
        val feedback = cachedFeedback
        val colors = cachedPalette

        // 背景色：轮换模式（color）→ 每道新题切换到下一个颜色；否则用色板第一个颜色
        val isNewQuestion = result != null && !firstUpdate && !force
        val bgColor = if (feedback == "color" && colors.size >= 2 && isNewQuestion) {
            val c = colors[rotationIndex % colors.size]
            rotationIndex++
            c
        } else {
            colors.firstOrNull()
                ?: android.graphics.Color.parseColor(AnswerRepository.DEFAULT_OVERLAY_BG)
        }
        // 隐藏后恢复的补渲染：保持原有背景色，不闪不换色
        if (!force) {
            applyBgColor(view, bgColor)
        }

        val (answer, meta) = OverlayTextFormatter.format(result)
        view.findViewById<TextView>(R.id.tvAnswer).text = answer
        val tvMeta = view.findViewById<TextView>(R.id.tvMeta)
        tvMeta.text = meta
        // 辅助文字为空或收起时隐藏，不占空白高度；窗口尺寸贴合当前内容
        tvMeta.visibility = if (collapsed || meta.isEmpty()) View.GONE else View.VISIBLE
        updateWindowSize(view)
        // 反馈：flash 模式做亮度闪烁；color 模式颜色本身已轮换；none 无反馈（v1.4/v1.5/v1.6）
        if (isNewQuestion && feedback == "flash") {
            flashOverlay(view)
        }
        lastRendered = result
        firstUpdate = false
    }

    /**
     * 应用背景色（覆盖 overlay_bg 的 solid 颜色）并同步文字/描边对比度：
     * - 无色（alpha=0）：无填充无描边，白字 + 暗色阴影（适配任意底层页面）；
     * - 浅色（v2.6，如淡蓝/淡绿）：深色文字 + 淡描边，去掉阴影；
     * - 深色：白字 + 半透明白描边。
     */
    private fun applyBgColor(view: View, color: Int) {
        // v2.8：mutate 后写颜色，避免修改 XML 常量状态被多个 Drawable 实例共享
        val bg = (view.background as? android.graphics.drawable.GradientDrawable)?.mutate()
            as? android.graphics.drawable.GradientDrawable ?: return
        if (view.background !== bg) view.background = bg
        when {
            android.graphics.Color.alpha(color) == 0 -> {
                bg.setColor(android.graphics.Color.TRANSPARENT)
                bg.setStroke(0, android.graphics.Color.TRANSPARENT)
                applyTextStyle(view, text = 0xFFFFFFFF.toInt(), meta = 0xCCFFFFFF.toInt(), shadow = true)
            }
            OverlayPalette.isLight(color) -> {
                bg.setColor(color)
                bg.setStroke(dpF(1f), 0x26000000)
                applyTextStyle(view, text = 0xFF1F2937.toInt(), meta = 0xB31F2937.toInt(), shadow = false)
            }
            else -> {
                bg.setColor(color)
                bg.setStroke(dpF(1f), 0x66FFFFFF)
                applyTextStyle(view, text = 0xFFFFFFFF.toInt(), meta = 0xCCFFFFFF.toInt(), shadow = false)
            }
        }
    }

    /** 统一设置文字颜色与阴影（无色透明底时加暗色阴影保证在浅色页面上可读；其余清除阴影） */
    private fun applyTextStyle(view: View, text: Int, meta: Int, shadow: Boolean) {
        val radius: Float = if (shadow) dpF(3f).toFloat() else 0f
        val shadowColor = if (shadow) 0xE6000000.toInt() else 0
        intArrayOf(R.id.tvTitle, R.id.tvAnswer, R.id.btnCollapse, R.id.btnClose)
            .forEach { id ->
                view.findViewById<TextView>(id)?.let {
                    it.setTextColor(text)
                    it.setShadowLayer(radius, 0f, 0f, shadowColor)
                }
            }
        view.findViewById<TextView>(R.id.tvMeta)?.let {
            it.setTextColor(meta)
            it.setShadowLayer(radius, 0f, 0f, shadowColor)
        }
    }

    /** 反馈-高亮闪烁：窗口亮度快速下降再恢复（约 0.4s） */
    private fun flashOverlay(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.animate().alpha(0.35f).setDuration(120).withEndAction {
            view.animate().alpha(1f).setDuration(260).start()
        }.start()
    }

    // ---------- 缩放（v2.5：窗口与文字同步缩放） ----------

    /**
     * 按缩放系数同时调整文字与窗口尺寸（padding、按钮内边距、答案区限高等），
     * 窗口宽高贴合当前显示内容（标题行/答案/辅助文字），宽度上限为屏幕宽（超出后文字换行）。
     */
    private fun applyScale(view: View) {
        val f = scaleFactor
        val (_, screenH) = screenSize()
        val root = view as? ViewGroup
        val pad = dpF(10f * f)
        root?.setPadding(pad, pad, pad, pad)
        root?.minimumWidth = 0

        view.findViewById<TextView>(R.id.tvAnswer)?.let {
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * f)
            val lp = it.layoutParams
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            (lp as? ViewGroup.MarginLayoutParams)?.topMargin = dpF(4f * f)
            it.layoutParams = lp
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                it.maxHeight = minOf(dpF(160f * f), (screenH * 0.6f).toInt().coerceAtLeast(dpF(40f)))
            }
        }
        view.findViewById<TextView>(R.id.tvTitle)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * f)
        view.findViewById<TextView>(R.id.tvMeta)?.let {
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f * f)
            (it.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin = dpF(2f * f)
        }
        view.findViewById<TextView>(R.id.btnCollapse)?.let {
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * f)
            val p = dpF(8f * f)
            it.setPadding(p, 0, p, 0)
        }
        view.findViewById<TextView>(R.id.btnClose)?.let {
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * f)
            val p = dpF(8f * f)
            it.setPadding(p, 0, p, 0)
        }
        // 文字尺寸变化后按内容重算窗口宽度（贴合内容，最小缩放下不再固定成长方形）
        updateWindowSize(view)
    }

    /** 按当前显示内容（标题行 / 答案 / 辅助文字）计算窗口宽度（px），上限为屏幕宽 */
    private fun computeWindowWidth(view: View): Int {
        val f = scaleFactor
        val (screenW, _) = screenSize()
        val pad = dpF(10f * f)
        val maxWinW = (screenW - dpF(4f)).coerceAtLeast(dpF(80f))
        var contentW = 0f

        val tvTitle = view.findViewById<TextView>(R.id.tvTitle)
        val btnCollapse = view.findViewById<TextView>(R.id.btnCollapse)
        val btnClose = view.findViewById<TextView>(R.id.btnClose)
        if (tvTitle != null && btnCollapse != null && btnClose != null) {
            contentW = maxOf(
                contentW,
                naturalTextWidth(tvTitle) +
                    naturalTextWidth(btnCollapse) + btnCollapse.paddingLeft + btnCollapse.paddingRight +
                    naturalTextWidth(btnClose) + btnClose.paddingLeft + btnClose.paddingRight
            )
        }
        val tvAnswer = view.findViewById<TextView>(R.id.tvAnswer)
        if (tvAnswer != null && tvAnswer.visibility == View.VISIBLE) {
            contentW = maxOf(contentW, naturalTextWidth(tvAnswer))
        }
        val tvMeta = view.findViewById<TextView>(R.id.tvMeta)
        if (tvMeta != null && tvMeta.visibility == View.VISIBLE) {
            contentW = maxOf(contentW, naturalTextWidth(tvMeta))
        }
        // 标题/按钮之间留 8dp 呼吸间距；另加 4dp 余量防字体测量取整/滚动条占位裁字
        return (contentW + dpF(12f * f) + pad * 2).toInt().coerceIn(dpF(60f), maxWinW)
    }

    /** 多行文本取最宽一行（单行文本即整行宽度） */
    private fun naturalTextWidth(tv: TextView): Float {
        val text = tv.text?.toString().orEmpty()
        if (text.isEmpty()) return 0f
        return text.split('\n').maxOfOrNull { tv.paint.measureText(it) } ?: 0f
    }

    /** 内容/缩放/收起状态变化后，更新窗口宽度（隐藏态不处理，恢复时统一计算） */
    private fun updateWindowSize(view: View) {
        if (hidden) return
        val lp = params ?: return
        val w = computeWindowWidth(view)
        if (lp.width != w) {
            lp.width = w
            runCatching { windowManager.updateViewLayout(view, lp) }
            view.post { clampPosition(view) }
        }
    }

    /** 把悬浮窗位置钳制在屏幕内（缩放/恢复后调用） */
    private fun clampPosition(view: View) {
        if (hidden) return
        val lp = params ?: return
        val (sw, sh) = screenSize()
        val w = if (view.width > 0) view.width else view.measuredWidth
        val h = if (view.height > 0) view.height else view.measuredHeight
        val nx = lp.x.coerceIn(0, (sw - w).coerceAtLeast(0))
        val ny = lp.y.coerceIn(0, (sh - h).coerceAtLeast(0))
        if (nx != lp.x || ny != lp.y) {
            lp.x = nx
            lp.y = ny
            runCatching { windowManager.updateViewLayout(view, lp) }
        }
    }

    /** 屏幕真实像素尺寸（全屏，含系统栏） */
    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun dpF(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
