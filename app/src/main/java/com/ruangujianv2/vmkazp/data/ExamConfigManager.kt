package com.ruangujianv2.vmkazp.data

import android.content.Context
import android.widget.ImageView
import com.ruangujianv2.vmkazp.R

class ExamConfigManager(private val context: Context) {

    fun getConfig(): ExamConfig {
        return ExamConfig(
            examUrl = context.getString(R.string.default_exam_url).trim(),
            exitPin = DEFAULT_EXIT_PIN
        )
    }

    fun verifyExitPin(inputPin: String): Boolean {
        return inputPin.trim() == DEFAULT_EXIT_PIN
    }

    fun loadLogoInto(imageView: ImageView) {
        imageView.setImageResource(R.drawable.logo)
    }

    companion object {
        const val DEFAULT_EXIT_PIN = "123456"
    }
}
