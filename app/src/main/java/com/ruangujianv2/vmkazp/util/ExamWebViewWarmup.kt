package com.ruangujianv2.vmkazp.util

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

object ExamWebViewWarmup {

    data class PreloadedWebView(
        val webView: WebView,
        val isFinished: Boolean
    )

    private var contextWrapper: MutableContextWrapper? = null
    private var warmWebView: WebView? = null
    private var preloadedUrl: String? = null
    private var isPreloadFinished = false
    private var hadLoadError = false

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun warmEngine(context: Context) {
        if (warmWebView != null) return
        val appContext = context.applicationContext
        try {
            val wrapper = MutableContextWrapper(appContext)
            val webView = WebView(wrapper)
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    cm.setAcceptThirdPartyCookies(webView, true)
                }
            } catch (_: Exception) {
            }

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = true
                allowFileAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                allowContentAccess = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    safeBrowsingEnabled = true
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
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    return StaticWebAssetCache.interceptIfEligible(appContext, request)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && request?.isForMainFrame == true) {
                        hadLoadError = true
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && url != "about:blank") {
                        isPreloadFinished = true
                    }
                }
            }

            contextWrapper = wrapper
            warmWebView = webView
        } catch (_: Throwable) {
            release()
        }
    }

    fun preloadExamPage(context: Context, examUrl: String) {
        val trimmed = examUrl.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return

        warmEngine(context)
        val webView = warmWebView ?: return
        if (preloadedUrl == trimmed && !hadLoadError) return

        preloadedUrl = trimmed
        isPreloadFinished = false
        hadLoadError = false
        try {
            webView.loadUrl(trimmed)
        } catch (_: Throwable) {
        }
    }

    fun takePreloadedWebView(activity: Activity, expectedUrl: String): PreloadedWebView? {
        val webView = warmWebView ?: return null
        val wrapper = contextWrapper ?: return null
        val matchesUrl = preloadedUrl == expectedUrl.trim()
        if (!matchesUrl || hadLoadError) {
            release()
            return null
        }

        val finished = isPreloadFinished
        warmWebView = null
        contextWrapper = null
        preloadedUrl = null
        isPreloadFinished = false
        hadLoadError = false

        wrapper.baseContext = activity
        return PreloadedWebView(webView = webView, isFinished = finished)
    }

    fun resetWebViewContextToApp(webView: WebView, context: Context) {
        val wrapper = webView.context as? MutableContextWrapper ?: return
        wrapper.baseContext = context.applicationContext
    }

    fun release() {
        val webView = warmWebView
        val wrapper = contextWrapper
        warmWebView = null
        contextWrapper = null
        preloadedUrl = null
        isPreloadFinished = false
        hadLoadError = false

        if (wrapper != null) {
            wrapper.baseContext = wrapper.applicationContext
        }
        if (webView != null) {
            try {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.destroy()
            } catch (_: Throwable) {
            }
        }
    }
}
