package com.qweexam.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.qweexam.app.MainActivity
import com.qweexam.app.R
import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.repository.AuthRepository
import com.qweexam.app.databinding.ActivityAuthBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2FA 设备鉴权（v1.2/v1.9）：应用启动入口。
 * - 已绑定当前设备 → 直接进入主界面；
 * - 未绑定 → 输入验证器 6 位动态码（密钥由 App 自动装配，无需用户输入）→ 绑定进入。
 */
class AuthActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAuthBinding
    private lateinit var repository: AuthRepository

    // v2.8：失败次数过多短暂锁定，增加 6 位 TOTP 暴力尝试成本
    private var failedAttempts = 0
    private var lockedUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAuthBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = AuthRepository(AppDatabase.get(this))

        binding.btnVerify.setOnClickListener { doVerify() }

        // 已绑定则直接放行
        lifecycleScope.launch {
            val bound = withContext(Dispatchers.IO) { repository.isBound(this@AuthActivity) }
            if (bound) {
                enterMain()
            }
        }
    }

    private fun doVerify() {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) {
            val seconds = ((lockedUntil - now) / 1000 + 1).toInt()
            Toast.makeText(
                this,
                getString(R.string.auth_too_many_attempts, seconds),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val code = binding.etCode.text.toString().trim()
        if (code.length != 6) {
            Toast.makeText(this, R.string.auth_code_format_hint, Toast.LENGTH_SHORT).show()
            return
        }
        binding.btnVerify.isEnabled = false
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository.verifyAndBind(this@AuthActivity, code)
            }
            binding.btnVerify.isEnabled = true
            if (ok) {
                failedAttempts = 0
                Toast.makeText(this@AuthActivity, R.string.auth_success, Toast.LENGTH_SHORT).show()
                enterMain()
            } else {
                failedAttempts++
                if (failedAttempts >= MAX_ATTEMPTS) {
                    failedAttempts = 0
                    lockedUntil = System.currentTimeMillis() + LOCKOUT_MS
                    Toast.makeText(
                        this@AuthActivity,
                        getString(R.string.auth_too_many_attempts, (LOCKOUT_MS / 1000).toInt()),
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(this@AuthActivity, R.string.auth_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        private const val MAX_ATTEMPTS = 5
        private const val LOCKOUT_MS = 30_000L
    }

    private fun enterMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
