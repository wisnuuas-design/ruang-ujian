package com.ruangujianv2.vmkazp

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.ruangujianv2.vmkazp.data.ExamConfigManager
import com.ruangujianv2.vmkazp.databinding.ActivityMainBinding
import com.ruangujianv2.vmkazp.databinding.DialogExamCompletedBinding
import com.ruangujianv2.vmkazp.databinding.DialogQrIphoneBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configManager: ExamConfigManager
    private var completionDialog: AlertDialog? = null
    private var qrDialog: AlertDialog? = null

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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExamCompletionIntent(intent)
    }

    override fun onDestroy() {
        completionDialog?.dismiss()
        completionDialog = null
        qrDialog?.dismiss()
        qrDialog = null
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
            showIphoneQrDialog()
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
        qrDialog?.dismiss()

        val dialogBinding = DialogQrIphoneBinding.inflate(LayoutInflater.from(this))
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnCloseQrDialog.setOnClickListener {
            dialog.dismiss()
        }

        qrDialog = dialog
        dialog.show()
    }

    companion object {
        const val EXTRA_EXAM_COMPLETED = "extra_exam_completed"
    }
}
