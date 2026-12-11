package com.ruangujianv2.vmkazp

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ruangujianv2.vmkazp.data.ExamConfigManager
import com.ruangujianv2.vmkazp.databinding.ActivityMainBinding
import com.ruangujianv2.vmkazp.databinding.DialogExamCompletedBinding
import com.ruangujianv2.vmkazp.databinding.DialogQrIphoneBinding
import com.ruangujianv2.vmkazp.util.ExamWebViewWarmup
import com.ruangujianv2.vmkazp.util.GoogleSiteQrFetcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configManager: ExamConfigManager
    private var completionDialog: AlertDialog? = null
    private var qrDialog: AlertDialog? = null
    private var qrDialogBinding: DialogQrIphoneBinding? = null
    private var loadedQrBitmap: Bitmap? = null
    private var qrFetchJob: Job? = null
    private var lastQrFetchSuccessMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configManager = ExamConfigManager(this)

        setupEdgeToEdgeInsets()
        bindConfigData()
        setupListeners()
        handleExamCompletionIntent(intent)
        scheduleWebViewEngineWarmup()
    }

    override fun onResume() {
        super.onResume()
        loadCachedThenRefreshQrIfNeeded()
    }

    override fun onPause() {
        qrFetchJob?.cancel()
        qrFetchJob = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExamCompletionIntent(intent)
    }

    override fun onDestroy() {
        qrFetchJob?.cancel()
        qrFetchJob = null
        completionDialog?.dismiss()
        completionDialog = null
        qrDialog?.dismiss()
        qrDialog = null
        qrDialogBinding = null
        super.onDestroy()
    }

    private fun setupEdgeToEdgeInsets() {
        val baseTopMargin = (24 * resources.displayMetrics.density).toInt()
        val baseBottomPadding = binding.mainContainer.paddingBottom
        val baseLeftPadding = binding.mainContainer.paddingLeft
        val baseRightPadding = binding.mainContainer.paddingRight

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            val badgeLp = binding.tvSecureBadge.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            badgeLp.topMargin = baseTopMargin + systemBars.top
            binding.tvSecureBadge.layoutParams = badgeLp

            view.setPadding(
                baseLeftPadding + systemBars.left,
                view.paddingTop,
                baseRightPadding + systemBars.right,
                baseBottomPadding + systemBars.bottom
            )
            insets
        }
    }

    private fun bindConfigData() {
        configManager.loadLogoInto(binding.ivSchoolLogo)
    }

    private fun setupListeners() {
        binding.btnStudentExam.setOnClickListener {
            startActivity(Intent(this, TermsActivity::class.java))
        }
        binding.cardIphoneQr.setOnClickListener {
            if (loadedQrBitmap != null) {
                showIphoneQrDialog()
            } else {
                refreshIphoneQrFromGoogleSite(forceShowLoading = true)
            }
        }
    }

    private fun scheduleWebViewEngineWarmup() {
        val examUrl = configManager.getConfig().examUrl
        Looper.myQueue().addIdleHandler {
            if (!isFinishing && !isDestroyed) {
                ExamWebViewWarmup.preloadExamPage(applicationContext, examUrl)
            }
            false
        }
    }

    private fun loadCachedThenRefreshQrIfNeeded() {
        val now = SystemClock.elapsedRealtime()
        val recentlyFetched = loadedQrBitmap != null && (now - lastQrFetchSuccessMs) < QR_REFRESH_COOLDOWN_MS
        if (recentlyFetched) return

        qrFetchJob?.cancel()
        qrFetchJob = lifecycleScope.launch {
            if (loadedQrBitmap == null) {
                val cached = GoogleSiteQrFetcher.loadCachedQr(applicationContext)
                if (cached != null) {
                    loadedQrBitmap = cached
                    renderQrState(isLoading = false)
                } else {
                    renderQrState(isLoading = true)
                }
            }
            val sourceUrl = getString(R.string.qr_iphone_source_url)
            val freshBitmap = GoogleSiteQrFetcher.fetchLatestQr(applicationContext, sourceUrl)
            if (freshBitmap != null) {
                loadedQrBitmap = freshBitmap
                lastQrFetchSuccessMs = SystemClock.elapsedRealtime()
            }
            renderQrState(isLoading = false)
        }
    }

    private fun refreshIphoneQrFromGoogleSite(forceShowLoading: Boolean = false) {
        qrFetchJob?.cancel()
        if (forceShowLoading || loadedQrBitmap == null) {
            renderQrState(isLoading = true)
        }
        val sourceUrl = getString(R.string.qr_iphone_source_url)
        qrFetchJob = lifecycleScope.launch {
            val freshBitmap = GoogleSiteQrFetcher.fetchLatestQr(applicationContext, sourceUrl)
            if (freshBitmap != null) {
                loadedQrBitmap = freshBitmap
                lastQrFetchSuccessMs = SystemClock.elapsedRealtime()
            }
            renderQrState(isLoading = false)
        }
    }

    private fun renderQrState(isLoading: Boolean) {
        val bitmap = loadedQrBitmap
        when {
            bitmap != null -> {
                binding.ivIphoneQrCode.setImageBitmap(bitmap)
                binding.ivIphoneQrCode.visibility = View.VISIBLE
                binding.pbIphoneQrLoading.visibility = View.GONE
                binding.layoutIphoneQrEmpty.visibility = View.GONE

                qrDialogBinding?.let { dialogBinding ->
                    dialogBinding.ivQrEnlarged.setImageBitmap(bitmap)
                    dialogBinding.ivQrEnlarged.visibility = View.VISIBLE
                    dialogBinding.pbQrDialogLoading.visibility = if (isLoading) View.VISIBLE else View.GONE
                }
            }
            isLoading -> {
                binding.ivIphoneQrCode.visibility = View.INVISIBLE
                binding.pbIphoneQrLoading.visibility = View.VISIBLE
                binding.layoutIphoneQrEmpty.visibility = View.GONE

                qrDialogBinding?.pbQrDialogLoading?.visibility = View.VISIBLE
            }
            else -> {
                binding.ivIphoneQrCode.visibility = View.INVISIBLE
                binding.pbIphoneQrLoading.visibility = View.GONE
                binding.layoutIphoneQrEmpty.visibility = View.VISIBLE

                qrDialogBinding?.pbQrDialogLoading?.visibility = View.GONE
            }
        }
    }

    private fun handleExamCompletionIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_EXAM_COMPLETED, false) != true) return
        intent.removeExtra(EXTRA_EXAM_COMPLETED)

        showExamCompletedDialog()
    }

    private fun showExamCompletedDialog() {
        if (isFinishing || isDestroyed) return
        completionDialog?.dismiss()

        val dialogBinding = DialogExamCompletedBinding.inflate(LayoutInflater.from(this))
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnExamCompletedOk.setOnClickListener {
            dialog.dismiss()
        }

        completionDialog = dialog
        dialog.show()
    }

    private fun showIphoneQrDialog() {
        if (isFinishing || isDestroyed) return
        val bitmap = loadedQrBitmap ?: return
        qrDialog?.dismiss()

        val dialogBinding = DialogQrIphoneBinding.inflate(LayoutInflater.from(this))
        dialogBinding.ivQrEnlarged.setImageBitmap(bitmap)
        dialogBinding.pbQrDialogLoading.visibility = View.GONE

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnRefreshQrDialog.setOnClickListener {
            dialogBinding.pbQrDialogLoading.visibility = View.VISIBLE
            refreshIphoneQrFromGoogleSite()
        }
        dialogBinding.btnCloseQrDialog.setOnClickListener {
            dialog.dismiss()
        }
        dialog.setOnDismissListener {
            if (qrDialog === dialog) {
                qrDialog = null
                qrDialogBinding = null
            }
        }

        qrDialogBinding = dialogBinding
        qrDialog = dialog
        dialog.show()
    }

    companion object {
        const val EXTRA_EXAM_COMPLETED = "extra_exam_completed"
        private const val QR_REFRESH_COOLDOWN_MS = 30_000L
    }
}
