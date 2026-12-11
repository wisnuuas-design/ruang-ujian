package com.ruangujianv2.vmkazp.util

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

object ExamWebViewWarmup {

    private var warmWebView: WebView? = null
    private var preloadedUrl: String? = null
    private var isPreloadFinished = false

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun warmEngine(context: Context) {
        if (warmWebView != null) return
        val appContext = context.applicationContext
        try {
            val webView = WebView(appContext)
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = true
                allowFileAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
                userAgentString = userAgentString
                    ?.replace("; wv)", ")")
                    ?.replace("; wv;", ";")
                    ?.replace(Regex("\\s+Version/\\d+\\.\\d+"), "")
            }
            webView.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.deny()
                }
            }
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && url != "about:blank") {
                        isPreloadFinished = true
                    }
                }
            }
            webView.loadUrl("about:blank")
            warmWebView = webView
        } catch (_: Throwable) {
            warmWebView = null
        }
    }

    fun preloadExamPage(context: Context, examUrl: String) {
        val trimmed = examUrl.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return

        warmEngine(context)
        val webView = warmWebView ?: return
        if (preloadedUrl == trimmed) return

        preloadedUrl = trimmed
        isPreloadFinished = false
        try {
            webView.loadUrl(trimmed)
        } catch (_: Throwable) {
        }
    }

    fun onExamActivityStarted() {
        val webView = warmWebView ?: return
        if (!isPreloadFinished) {
            try {
                webView.stopLoading()
            } catch (_: Throwable) {
            }
        }
    }

    fun release() {
        val webView = warmWebView ?: return
        warmWebView = null
        preloadedUrl = null
        isPreloadFinished = false
        try {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        } catch (_: Throwable) {
        }
    }
}
