package com.ruangujianv2.vmkazp.util

import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.InetAddress
import java.net.URI

object WebEngineWarmup {

    private val warmupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isEngineWarmed = false

    @Volatile
    private var lastWarmedHost: String? = null

    fun scheduleWarmup(context: Context, examUrl: String) {
        val appContext = context.applicationContext
        val host = extractHost(examUrl)
        if (!host.isNullOrBlank() && host != lastWarmedHost) {
            lastWarmedHost = host
            warmupScope.launch {
                try {
                    InetAddress.getAllByName(host)
                } catch (_: Exception) {
                }
            }
        }

        if (isEngineWarmed) return
        Looper.myQueue().addIdleHandler {
            if (!isEngineWarmed) {
                isEngineWarmed = true
                try {
                    CookieManager.getInstance()
                    WebStorage.getInstance()
                    WebSettings.getDefaultUserAgent(appContext)
                } catch (_: Exception) {
                }
            }
            false
        }
    }

    private fun extractHost(url: String): String? {
        return try {
            URI(url.trim()).host?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
