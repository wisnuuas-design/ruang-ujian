package com.ruangujianv2.vmkazp

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.ruangujianv2.vmkazp.data.ExamConfigManager
import com.ruangujianv2.vmkazp.databinding.ActivityTermsBinding
import com.ruangujianv2.vmkazp.security.ExamSecurityHelper
import com.ruangujianv2.vmkazp.util.ExamWebViewWarmup

class TermsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTermsBinding

    private val mainHandler = Handler(Looper.getMainLooper())

    private var isSecureFlagReady = true
    private var isFullscreenReady = true
    private var isSingleWindowReady = false
    private var isNetworkReady = false
    private var isLockTaskReady = false

    private var hasAutoRequestedPinning = false
    private var isLaunchingExam = false

    private val pinStatePollingRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || isLaunchingExam) return
            val pinnedAndFocused = ExamSecurityHelper.isLockTaskActive(this@TermsActivity) &&
                hasWindowFocus()
            if (pinnedAndFocused != isLockTaskReady) {
                refreshSystemChecks()
            }
            mainHandler.postDelayed(this, PIN_POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityTermsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupEdgeToEdgeInsets()
        setupBackNavigation()
        setupListeners()
        refreshSystemChecks()
        scheduleExamPagePreload()
    }

    private fun scheduleExamPagePreload() {
        val examUrl = ExamConfigManager(this).getConfig().examUrl
        Looper.myQueue().addIdleHandler {
            if (!isFinishing && !isDestroyed && !isLaunchingExam) {
                ExamWebViewWarmup.preloadExamPage(applicationContext, examUrl)
            }
            false
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSystemChecks()

        if (!ExamSecurityHelper.isLockTaskActive(this) && !hasAutoRequestedPinning) {
            hasAutoRequestedPinning = true
            binding.termsRoot.post {
                if (!isFinishing && !isDestroyed && !ExamSecurityHelper.isLockTaskActive(this)) {
                    ExamSecurityHelper.startLockTaskSafely(this)
                }
            }
        }

        mainHandler.removeCallbacks(pinStatePollingRunnable)
        mainHandler.postDelayed(pinStatePollingRunnable, PIN_POLL_INTERVAL_MS)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(pinStatePollingRunnable)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshSystemChecks()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        refreshSystemChecks()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun setupEdgeToEdgeInsets() {
        val topBarInitialTop = binding.topBar.paddingTop
        val bottomBarInitialBottom = binding.bottomActionBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.termsRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(
                binding.topBar.paddingLeft,
                topBarInitialTop + systemBars.top,
                binding.topBar.paddingRight,
                binding.topBar.paddingBottom
            )
            binding.bottomActionBar.setPadding(
                binding.bottomActionBar.paddingLeft,
                binding.bottomActionBar.paddingTop,
                binding.bottomActionBar.paddingRight,
                bottomBarInitialBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                exitTermsSafely()
            }
        })
    }

    private fun exitTermsSafely() {
        ExamSecurityHelper.stopLockTaskSafely(this)
        finish()
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            exitTermsSafely()
        }

        binding.btnRecheckNetwork.setOnClickListener {
            refreshSystemChecks()
        }

        binding.btnPinScreenNow.setOnClickListener {
            ExamSecurityHelper.startLockTaskSafely(this)
            refreshSystemChecks()
        }

        binding.btnOpenPinSettings.setOnClickListener {
            hasAutoRequestedPinning = false
            try {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }

        binding.cardRuleNoSwitch.setOnClickListener {
            binding.cbRuleNoSwitch.isChecked = !binding.cbRuleNoSwitch.isChecked
        }
        binding.cbRuleNoSwitch.setOnCheckedChangeListener { _, isChecked ->
            updateCardCheckStyle(binding.cardRuleNoSwitch, isChecked)
            updateContinueButtonState()
        }

        binding.btnContinueExam.setOnClickListener {
            refreshSystemChecks()
            if (isAllRequirementsMet()) {
                isLaunchingExam = true
                startActivity(Intent(this, ExamWebViewActivity::class.java))
                finish()
            }
        }
    }

    private fun refreshSystemChecks() {
        isSecureFlagReady = true
        isFullscreenReady = true
        isSingleWindowReady = ExamSecurityHelper.isSingleWindowMode(this)
        isNetworkReady = ExamSecurityHelper.isNetworkAvailable(this)
        isLockTaskReady = ExamSecurityHelper.isLockTaskActive(this) && hasWindowFocus()

        // Item 1: Anti-Screenshot
        binding.ivCheckSecure.setImageResource(R.drawable.ic_check_circle)
        updateCardCheckStyle(binding.cardCheckSecure, true)

        // Item 2: Fullscreen & Nav Lock
        binding.ivCheckFullscreen.setImageResource(R.drawable.ic_check_circle)
        binding.tvFullscreenDesc.text = getString(R.string.check_fullscreen_desc)
        binding.tvFullscreenDesc.setTextColor(
            ContextCompat.getColor(this, R.color.ruang_ujian_text_secondary)
        )
        binding.btnOpenSidebarSettings.visibility = View.GONE
        updateCardCheckStyle(binding.cardCheckFullscreen, true)

        // Item 3: Single Window Check
        if (isSingleWindowReady) {
            binding.ivCheckSingleWindow.setImageResource(R.drawable.ic_check_circle)
            binding.tvSingleWindowDesc.text = getString(R.string.check_single_window_desc)
            binding.tvSingleWindowDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_text_secondary)
            )
        } else {
            binding.ivCheckSingleWindow.setImageResource(R.drawable.ic_pending_circle)
            binding.tvSingleWindowDesc.text = getString(R.string.check_single_window_failed)
            binding.tvSingleWindowDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_danger)
            )
        }
        updateCardCheckStyle(binding.cardCheckSingleWindow, isSingleWindowReady)

        // Item 4: Network Check
        if (isNetworkReady) {
            binding.ivCheckNetwork.setImageResource(R.drawable.ic_check_circle)
            binding.tvNetworkDesc.text = getString(R.string.check_network_desc)
            binding.tvNetworkDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_text_secondary)
            )
            binding.btnRecheckNetwork.visibility = View.GONE
        } else {
            binding.ivCheckNetwork.setImageResource(R.drawable.ic_pending_circle)
            binding.tvNetworkDesc.text = getString(R.string.check_network_offline)
            binding.tvNetworkDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_danger)
            )
            binding.btnRecheckNetwork.visibility = View.VISIBLE
        }
        updateCardCheckStyle(binding.cardCheckNetwork, isNetworkReady)

        // Item 5: Screen Pinning / Aplikasi Disematkan Check
        if (isLockTaskReady) {
            binding.ivCheckLockTask.setImageResource(R.drawable.ic_check_circle)
            binding.tvLockTaskDesc.text = getString(R.string.check_lock_task_ready)
            binding.tvLockTaskDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_text_secondary)
            )
            binding.layoutLockTaskActions.visibility = View.GONE
        } else {
            binding.ivCheckLockTask.setImageResource(R.drawable.ic_pending_circle)
            val settingDisabled = ExamSecurityHelper.isAppPinningExplicitlyDisabled(this)
            binding.tvLockTaskDesc.text = if (settingDisabled) {
                getString(R.string.check_lock_task_disabled_settings)
            } else {
                getString(R.string.check_lock_task_pending)
            }
            binding.tvLockTaskDesc.setTextColor(
                ContextCompat.getColor(this, R.color.ruang_ujian_warning)
            )
            binding.layoutLockTaskActions.visibility = View.VISIBLE
            binding.btnOpenPinSettings.visibility =
                if (settingDisabled) View.VISIBLE else View.GONE
        }
        updateCardCheckStyle(binding.cardCheckLockTask, isLockTaskReady)

        updateContinueButtonState()
    }

    private fun updateCardCheckStyle(
        card: com.google.android.material.card.MaterialCardView,
        checked: Boolean
    ) {
        val strokeColor = if (checked) {
            ContextCompat.getColor(this, R.color.ruang_ujian_success_border)
        } else {
            ContextCompat.getColor(this, R.color.ruang_ujian_outline)
        }
        card.strokeColor = strokeColor
        card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.ruang_ujian_surface))
    }

    private fun isAllRequirementsMet(): Boolean {
        return isSecureFlagReady &&
            isFullscreenReady &&
            isSingleWindowReady &&
            isNetworkReady &&
            isLockTaskReady &&
            binding.cbRuleNoSwitch.isChecked
    }

    private fun updateContinueButtonState() {
        var fulfilledCount = 0
        if (isSecureFlagReady) fulfilledCount++
        if (isFullscreenReady) fulfilledCount++
        if (isSingleWindowReady) fulfilledCount++
        if (isNetworkReady) fulfilledCount++
        if (isLockTaskReady) fulfilledCount++
        if (binding.cbRuleNoSwitch.isChecked) fulfilledCount++

        binding.progressChecklist.progress = fulfilledCount
        binding.tvProgressSummary.text = getString(
            R.string.terms_progress_format,
            fulfilledCount,
            TOTAL_REQUIREMENTS
        )

        val ready = isAllRequirementsMet()
        binding.btnContinueExam.isEnabled = ready
        binding.btnContinueExam.alpha = if (ready) 1.0f else 0.55f
    }

    companion object {
        private const val TOTAL_REQUIREMENTS = 6
        private const val PIN_POLL_INTERVAL_MS = 350L
    }
}
