package com.qweexam.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.qweexam.app.databinding.ActivityMainBinding
import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.repository.AnswerRepository
import com.qweexam.app.service.AnswerOverlayService
import com.qweexam.app.service.DoubleTapSettings
import com.qweexam.app.service.OverlayPalette
import com.qweexam.app.ui.AnswerStore
import com.qweexam.app.ui.BankListActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 企微考试 - 主界面
 *
 * 三大入口：题库管理 / 开始答题（悬浮窗）/ 设置（无障碍设置页）。
 * 首页显示：版本、无障碍状态、当前激活题库（v1.3）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var answerRepository: AnswerRepository

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshNotifyHint() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        answerRepository = AnswerRepository(AppDatabase.get(this))

        binding.tvVersion.text = getString(R.string.version_format, BuildConfig.VERSION_NAME)

        binding.btnBank.setOnClickListener {
            startActivity(Intent(this, BankListActivity::class.java))
        }
        binding.btnQuiz.setOnClickListener { toggleOverlay() }
        binding.btnOverlaySettings.setOnClickListener { showOverlaySettingsDialog() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        // 通知权限提示横幅（v2.1）：点击直接请求权限
        binding.tvNotifyHint.setOnClickListener {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // 悬浮窗运行状态 → 按钮文字（开始/停止），实时联动
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                AnswerStore.overlayRunning.collect { running ->
                    binding.btnQuiz.text = getString(
                        if (running) R.string.btn_stop_quiz else R.string.btn_start_quiz
                    )
                    binding.btnQuiz.setIconResource(
                        if (running) R.drawable.ic_stop else R.drawable.ic_play
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val serviceOn = isAccessibilityEnabled()
        binding.tvServiceStatus.text = getString(
            if (serviceOn) R.string.service_status_on else R.string.service_status_off
        )
        binding.viewServiceDot.setBackgroundResource(
            if (serviceOn) R.drawable.bg_status_on else R.drawable.bg_status_off
        )
        binding.btnQuiz.text = getString(
            if (AnswerStore.overlayRunning.value) R.string.btn_stop_quiz else R.string.btn_start_quiz
        )
        binding.btnQuiz.setIconResource(
            if (AnswerStore.overlayRunning.value) R.drawable.ic_stop else R.drawable.ic_play
        )
        refreshActiveBank()
        refreshNotifyHint()
    }

    /** Android 13+ 且未授予通知权限时显示提示横幅 */
    private fun shouldShowNotifyHint(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED

    private fun refreshNotifyHint() {
        binding.tvNotifyHint.visibility =
            if (shouldShowNotifyHint()) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** 显示当前激活题库：大号题数 + 题库名（v3.0 首页机读卡卡片） */
    private fun refreshActiveBank() {
        lifecycleScope.launch {
            val (count, name) = withContext(Dispatchers.IO) {
                val db = AppDatabase.get(this@MainActivity)
                if (answerRepository.matchMode() == "all") {
                    db.questionDao().countAll() to getString(R.string.scope_all_name)
                } else {
                    val bankId = answerRepository.currentBankId()
                    if (bankId == null) {
                        null to getString(R.string.scope_none_name)
                    } else {
                        val bank = db.bankDao().getById(bankId)
                        db.questionDao().countByBank(bankId) to (bank?.name ?: "题库#$bankId")
                    }
                }
            }
            binding.tvBankCount.text = count?.toString() ?: "—"
            binding.tvBankUnit.visibility = if (count == null) View.GONE else View.VISIBLE
            binding.tvBankName.text = if (count == null) {
                getString(R.string.scope_none_name) + "，" + getString(R.string.scope_none_hint)
            } else {
                name
            }
        }
    }

    private fun toggleOverlay() {
        if (AnswerStore.overlayRunning.value) {
            stopService(Intent(this, AnswerOverlayService::class.java))
            return
        }
        // 1) 悬浮窗权限
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            Toast.makeText(this, R.string.overlay_permission_hint, Toast.LENGTH_LONG).show()
            return
        }
        // 2) 无障碍权限
        if (!isAccessibilityEnabled()) {
            Toast.makeText(this, R.string.accessibility_not_enabled_hint, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        // 3) 通知权限（Android 13+，仅此刻请求一次，避免每次回首页弹窗造成卡顿）
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // 4) 启动悬浮窗（按钮文案由 AnswerStore.overlayRunning 联动更新，v2.8 去掉手动置位避免启动失败时卡在“停止答题”）
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(Intent(this, AnswerOverlayService::class.java))
        } else {
            startService(Intent(this, AnswerOverlayService::class.java))
        }
    }

    private fun showToast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** 悬浮窗自定义设置弹窗（v1.5/v1.6）：反馈方式 + 多选轮换色板 */
    private fun showOverlaySettingsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.overlay_settings_dialog, null)
        val rg = dialogView.findViewById<android.widget.RadioGroup>(R.id.rgFeedback)
        val swatchContainer = dialogView.findViewById<android.widget.LinearLayout>(R.id.swatchContainer)

        // v2.5 双击隐藏控件
        val cbDoubleTap = dialogView.findViewById<android.widget.CheckBox>(R.id.cbDoubleTapEnabled)
        val sbInterval = dialogView.findViewById<android.widget.SeekBar>(R.id.sbDoubleTapInterval)
        val tvInterval = dialogView.findViewById<android.widget.TextView>(R.id.tvDoubleTapInterval)
        val sbTolerance = dialogView.findViewById<android.widget.SeekBar>(R.id.sbDoubleTapTolerance)
        val tvTolerance = dialogView.findViewById<android.widget.TextView>(R.id.tvDoubleTapTolerance)
        val cbZoneFull = dialogView.findViewById<android.widget.CheckBox>(R.id.cbZoneFull)
        val zoneBoxes = listOf(R.id.cbZone0, R.id.cbZone1, R.id.cbZone2, R.id.cbZone3)
            .map { dialogView.findViewById<android.widget.CheckBox>(it) }
        val tvZoneHint = dialogView.findViewById<android.widget.TextView>(R.id.tvDoubleTapZoneHint)
        val zoneLabelRes = listOf(
            R.string.overlay_double_tap_zone_tl,
            R.string.overlay_double_tap_zone_tr,
            R.string.overlay_double_tap_zone_bl,
            R.string.overlay_double_tap_zone_br
        )
        var updatingUi = false

        sbInterval.max = (DoubleTapSettings.MAX_INTERVAL_MS - DoubleTapSettings.MIN_INTERVAL_MS).toInt()
        sbTolerance.max = (DoubleTapSettings.MAX_TOLERANCE_DP - DoubleTapSettings.MIN_TOLERANCE_DP).toInt()

        fun refreshDoubleTapUi() {
            if (updatingUi) return
            val intervalMs = DoubleTapSettings.MIN_INTERVAL_MS + sbInterval.progress
            tvInterval.text = getString(R.string.overlay_double_tap_interval_value, intervalMs.toInt())
            val toleranceDp = DoubleTapSettings.MIN_TOLERANCE_DP + sbTolerance.progress
            tvTolerance.text = getString(R.string.overlay_double_tap_tolerance_value, toleranceDp.toInt())
            val enabled = cbDoubleTap.isChecked
            sbInterval.isEnabled = enabled
            sbTolerance.isEnabled = enabled
            cbZoneFull.isEnabled = enabled
            zoneBoxes.forEach { it.isEnabled = enabled }
            val current = if (cbZoneFull.isChecked) {
                getString(R.string.overlay_double_tap_zone_full)
            } else {
                zoneBoxes.mapIndexedNotNull { i, cb ->
                    if (cb.isChecked) getString(zoneLabelRes[i]) else null
                }.joinToString("、")
            }
            tvZoneHint.text = getString(R.string.overlay_double_tap_zone_current, current)
        }

        cbDoubleTap.setOnCheckedChangeListener { _, _ -> refreshDoubleTapUi() }
        sbInterval.setOnSeekBarChangeListener(onSeekBarChanged { refreshDoubleTapUi() })
        sbTolerance.setOnSeekBarChangeListener(onSeekBarChanged { refreshDoubleTapUi() })

        // 全屏（默认）与四象限互斥：勾全屏 → 清空区域；取消全屏但无区域 → 自动回全屏
        cbZoneFull.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            if (checked) {
                updatingUi = true
                zoneBoxes.forEach { it.isChecked = false }
                updatingUi = false
            } else if (zoneBoxes.none { it.isChecked }) {
                updatingUi = true
                cbZoneFull.isChecked = true
                updatingUi = false
            }
            refreshDoubleTapUi()
        }
        zoneBoxes.forEach { cb ->
            cb.setOnCheckedChangeListener { _, checked ->
                if (updatingUi) return@setOnCheckedChangeListener
                if (checked) {
                    if (cbZoneFull.isChecked) {
                        updatingUi = true
                        cbZoneFull.isChecked = false
                        updatingUi = false
                    }
                    // 最多 3 个区域；第 4 个区域由「全屏（默认）」选项承担
                    if (zoneBoxes.count { it.isChecked } > 3) {
                        updatingUi = true
                        cb.isChecked = false
                        updatingUi = false
                        showToast(getString(R.string.overlay_double_tap_zone_max))
                    }
                } else if (zoneBoxes.none { it.isChecked }) {
                    // 取消最后一个区域 → 回到全屏
                    updatingUi = true
                    cbZoneFull.isChecked = true
                    updatingUi = false
                }
                refreshDoubleTapUi()
            }
        }

        // 预设色板（多选；v2.6 含浅色系，定义在 OverlayPalette）
        val presets = OverlayPalette.PRESETS
        val selected = mutableListOf<String>()
        // v2.8：设置读取完成前禁用“确定”，避免异步加载未完成时用默认值覆盖已存配置
        var settingsLoaded = false
        var dialogRef: androidx.appcompat.app.AlertDialog? = null

        lifecycleScope.launch {
            val (feedback, colorsHex, doubleTap) = withContext(Dispatchers.IO) {
                Triple(
                    answerRepository.overlayFeedback(),
                    answerRepository.overlayColors().map { "#%08X".format(it) },
                    answerRepository.doubleTapSettings()
                )
            }
            when (feedback) {
                "none" -> rg.check(R.id.rbFeedbackNone)
                "color" -> rg.check(R.id.rbFeedbackColor)
                else -> rg.check(R.id.rbFeedbackFlash)
            }
            selected.clear()
            if (colorsHex.contains(OverlayPalette.TRANSPARENT)) {
                selected.add(OverlayPalette.TRANSPARENT)
            } else {
                selected.addAll(colorsHex)
            }

            presets.forEach { (name, hex) ->
                val transparent = hex == OverlayPalette.TRANSPARENT
                val swatch = android.widget.FrameLayout(this@MainActivity).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        dp(44), dp(44)
                    ).apply { marginEnd = dp(10) }
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        if (transparent) {
                            // 无色/透明：透明底 + 灰色描边 + ∅ 标记，便于识别
                            setColor(android.graphics.Color.TRANSPARENT)
                            setStroke(dp(1), 0x66000000)
                        } else {
                            setColor(android.graphics.Color.parseColor(hex))
                        }
                    }
                    isClickable = true
                    contentDescription = name
                    setOnClickListener {
                        // 「无色」为透明背景，与彩色互斥（保证选中无色后立即生效为透明底，而不是被其他颜色压住）
                        if (transparent) {
                            if (selected.contains(hex)) {
                                selected.remove(hex)
                            } else {
                                selected.clear()
                                selected.add(hex)
                            }
                        } else {
                            selected.remove(OverlayPalette.TRANSPARENT)
                            if (selected.contains(hex)) selected.remove(hex) else selected.add(hex)
                        }
                        refreshSwatchBorders(swatchContainer, presets, selected)
                    }
                }
                if (transparent) {
                    swatch.addView(android.widget.TextView(this@MainActivity).apply {
                        text = "∅"
                        gravity = android.view.Gravity.CENTER
                        setTextColor(0x991F1B16.toInt())
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    })
                } else {
                    // 选中标记：对勾（深浅色块自动选墨色/白色）
                    swatch.addView(android.widget.TextView(this@MainActivity).apply {
                        tag = "check"
                        text = "✓"
                        gravity = android.view.Gravity.CENTER
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
                        visibility = android.view.View.GONE
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    })
                }
                swatchContainer.addView(swatch)
            }
            refreshSwatchBorders(swatchContainer, presets, selected)

            // v2.5 回填双击隐藏设置
            updatingUi = true
            cbDoubleTap.isChecked = doubleTap.enabled
            sbInterval.progress = (doubleTap.intervalMs - DoubleTapSettings.MIN_INTERVAL_MS).toInt()
                .coerceIn(0, sbInterval.max)
            sbTolerance.progress = (doubleTap.toleranceDp - DoubleTapSettings.MIN_TOLERANCE_DP).toInt()
                .coerceIn(0, sbTolerance.max)
            val mask = DoubleTapSettings.sanitizeMask(doubleTap.zonesMask)
            if (mask == DoubleTapSettings.FULL_SCREEN_MASK) {
                cbZoneFull.isChecked = true
                zoneBoxes.forEach { it.isChecked = false }
            } else {
                cbZoneFull.isChecked = false
                zoneBoxes.forEachIndexed { i, cb -> cb.isChecked = (mask and (1 shl i)) != 0 }
            }
            updatingUi = false
            refreshDoubleTapUi()
            settingsLoaded = true
            dialogRef?.takeIf { it.isShowing }
                ?.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                ?.isEnabled = true
        }

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.overlay_settings_title)
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialogRef = dialog
        dialog.setOnShowListener {
            val positive = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = settingsLoaded
            positive.setOnClickListener {
                if (!settingsLoaded) return@setOnClickListener
                val mode = when (rg.checkedRadioButtonId) {
                    R.id.rbFeedbackNone -> "none"
                    R.id.rbFeedbackColor -> "color"
                    else -> "flash"
                }
                if (mode == "color" && selected.size < 2) {
                    showToast(getString(R.string.overlay_colors_min))
                    return@setOnClickListener
                }
                val intervalMs = DoubleTapSettings.clampInterval(
                    DoubleTapSettings.MIN_INTERVAL_MS + sbInterval.progress
                )
                val toleranceDp = DoubleTapSettings.clampTolerance(
                    DoubleTapSettings.MIN_TOLERANCE_DP + sbTolerance.progress
                )
                var zoneMask = DoubleTapSettings.FULL_SCREEN_MASK
                if (!cbZoneFull.isChecked) {
                    var m = 0
                    zoneBoxes.forEachIndexed { i, cb -> if (cb.isChecked) m = m or (1 shl i) }
                    zoneMask = DoubleTapSettings.sanitizeMask(m)
                }
                val dtSettings = DoubleTapSettings(
                    enabled = cbDoubleTap.isChecked,
                    intervalMs = intervalMs,
                    toleranceDp = toleranceDp,
                    zonesMask = zoneMask
                )
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        answerRepository.setOverlayFeedback(mode)
                        answerRepository.setOverlayColors(selected)
                        answerRepository.saveDoubleTapSettings(dtSettings)
                    }
                    // 运行中的悬浮窗服务实时生效（双击设置 + 背景色立即刷新）
                    AnswerStore.doubleTapSettings.value = dtSettings
                    AnswerStore.overlaySettingsTick.value += 1
                    dialog.dismiss()
                    showToast(getString(R.string.overlay_settings_saved))
                }
            }
        }
        dialog.show()
    }

    private fun refreshSwatchBorders(
        container: android.widget.LinearLayout,
        presets: List<Pair<String, String>>,
        selected: List<String>
    ) {
        for (i in 0 until container.childCount) {
            val swatch = container.getChildAt(i)
            val bg = swatch.background as android.graphics.drawable.GradientDrawable
            val hex = presets[i].second
            val lightSwatch = hex != OverlayPalette.TRANSPARENT &&
                OverlayPalette.isLight(android.graphics.Color.parseColor(hex))
            val check = (swatch as? android.view.ViewGroup)
                ?.findViewWithTag<android.widget.TextView>("check")
            if (selected.contains(hex)) {
                bg.setStroke(dp(2), ContextCompat.getColor(this, R.color.qwe_primary))
                if (check != null) {
                    check.visibility = android.view.View.VISIBLE
                    val base = android.graphics.Color.parseColor(hex)
                    // 预设带 90% 不透明度，按叠加白底后的实际亮度选对勾颜色
                    val comp = android.graphics.Color.rgb(
                        (0.902f * android.graphics.Color.red(base) + 25f).toInt(),
                        (0.902f * android.graphics.Color.green(base) + 25f).toInt(),
                        (0.902f * android.graphics.Color.blue(base) + 25f).toInt()
                    )
                    check.setTextColor(
                        if (OverlayPalette.luminance(comp) >= 120) 0xFF1F1B16.toInt() else 0xFFFFFFFF.toInt()
                    )
                }
            } else if (lightSwatch) {
                // 浅色块在浅色弹窗背景上对比弱，未选中时用稍深的描边让边界清晰（v2.6）
                bg.setStroke(dp(1), 0x4D000000)
                check?.visibility = android.view.View.GONE
            } else {
                bg.setStroke(dp(1), 0x33000000)
                check?.visibility = android.view.View.GONE
            }
        }
    }

    private fun onSeekBarChanged(onChange: () -> Unit): android.widget.SeekBar.OnSeekBarChangeListener =
        object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) =
                onChange()

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        // 系统存储的是完整组件名（com.qweexam.app/com.qweexam.app.service.QuizAccessibilityService），
        // 匹配类名即可（不同 ROM 前缀格式可能不同）
        return enabled.contains(".service.QuizAccessibilityService")
    }
}
