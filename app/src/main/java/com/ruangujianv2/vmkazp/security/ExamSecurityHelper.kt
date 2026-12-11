package com.ruangujianv2.vmkazp.security

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File

object ExamSecurityHelper {

    fun applyExamWindowProtections(activity: Activity) {
        val window = activity.window
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setMaxScreenBrightness(activity)
    }

    fun setMaxScreenBrightness(activity: Activity) {
        val window = activity.window
        val lp = window.attributes
        if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL) {
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = lp
        }
    }

    @Suppress("DEPRECATION")
    fun enableImmersiveFullscreen(activity: Activity) {
        val window = activity.window

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            if (lp.layoutInDisplayCutoutMode !=
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            ) {
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = lp
            }
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val desiredFlags = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
            if (window.decorView.systemUiVisibility != desiredFlags) {
                window.decorView.systemUiVisibility = desiredFlags
            }
        }
    }

    fun areSystemBarsVisible(activity: Activity): Boolean {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView) ?: return true
        return insets.isVisible(WindowInsetsCompat.Type.statusBars()) ||
            insets.isVisible(WindowInsetsCompat.Type.navigationBars())
    }

    fun isKeyboardVisible(activity: Activity): Boolean {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView) ?: return false
        return insets.isVisible(WindowInsetsCompat.Type.ime())
    }

    @Suppress("DEPRECATION")
    fun installSystemUiRelockListener(
        activity: Activity,
        shouldLockProvider: () -> Boolean,
        onSystemBarPullAttempt: () -> Unit = {}
    ) {
        val decorView = activity.window.decorView

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            decorView.setOnSystemUiVisibilityChangeListener { visibility ->
                if (shouldLockProvider() &&
                    !isKeyboardVisible(activity) &&
                    (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0
                ) {
                    decorView.post {
                        if (shouldLockProvider() && !isKeyboardVisible(activity)) {
                            enableImmersiveFullscreen(activity)
                            onSystemBarPullAttempt()
                        }
                    }
                }
            }
        } else {
            ViewCompat.setOnApplyWindowInsetsListener(decorView) { view, insets ->
                val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
                if (shouldLockProvider() && !imeVisible) {
                    val statusVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars())
                    val navVisible = insets.isVisible(WindowInsetsCompat.Type.navigationBars())
                    if (statusVisible || navVisible) {
                        view.post {
                            if (shouldLockProvider() && !isKeyboardVisible(activity)) {
                                enableImmersiveFullscreen(activity)
                                if (statusVisible) {
                                    onSystemBarPullAttempt()
                                }
                            }
                        }
                    }
                }
                ViewCompat.onApplyWindowInsets(view, insets)
            }
        }
    }

    fun startLockTaskSafely(activity: Activity): Boolean {
        return try {
            if (!isLockTaskActive(activity)) {
                activity.startLockTask()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopLockTaskSafely(activity: Activity) {
        try {
            if (isLockTaskActive(activity)) {
                activity.stopLockTask()
            }
        } catch (_: Exception) {
        }
    }

    fun isLockTaskActive(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        } else {
            @Suppress("DEPRECATION")
            am.isInLockTaskMode
        }
    }

    fun isAppPinningExplicitlyDisabled(context: Context): Boolean {
        return try {
            val state = Settings.Secure.getInt(context.contentResolver, "lock_to_app_enabled", -1)
            state == 0
        } catch (_: Exception) {
            false
        }
    }

    fun isBlockedKeyOrShortcut(event: KeyEvent): Boolean {
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            return true
        }

        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_BACK ||
            keyCode == KeyEvent.KEYCODE_HOME ||
            keyCode == KeyEvent.KEYCODE_APP_SWITCH ||
            keyCode == KeyEvent.KEYCODE_MENU ||
            keyCode == KeyEvent.KEYCODE_SEARCH ||
            keyCode == KeyEvent.KEYCODE_NOTIFICATION ||
            keyCode == KeyEvent.KEYCODE_SETTINGS ||
            keyCode == KeyEvent.KEYCODE_EXPLORER
        ) {
            return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && keyCode == KeyEvent.KEYCODE_ASSIST) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && keyCode == KeyEvent.KEYCODE_ALL_APPS) {
            return true
        }

        return false
    }

    fun isSingleWindowMode(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (activity.isInMultiWindowMode || activity.isInPictureInPictureMode) {
                return false
            }
        }
        return true
    }

    @Suppress("DEPRECATION")
    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(network) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            val info = cm.activeNetworkInfo
            info != null && info.isConnected
        }
    }

    @Suppress("DEPRECATION")
    fun clearWebViewSessionData(context: Context, webView: WebView?) {
        webView?.apply {
            stopLoading()
            clearHistory()
            clearFormData()
            clearCache(true)
            clearSslPreferences()
            loadUrl("about:blank")
        }

        try {
            WebStorage.getInstance().deleteAllData()
        } catch (_: Exception) {
        }

        try {
            val cookieManager = CookieManager.getInstance()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                cookieManager.removeAllCookies(null)
                cookieManager.flush()
            } else {
                cookieManager.removeAllCookie()
            }
        } catch (_: Exception) {
        }

        try {
            context.deleteDatabase("webview.db")
            context.deleteDatabase("webviewCache.db")
        } catch (_: Exception) {
        }

        try {
            val webViewCacheDir = File(context.cacheDir, "WebView")
            if (webViewCacheDir.exists()) {
                webViewCacheDir.deleteRecursively()
            }
            val chromiumCacheDir = File(context.cacheDir, "org.chromium.android_webview")
            if (chromiumCacheDir.exists()) {
                chromiumCacheDir.deleteRecursively()
            }
            val appWebViewDir = context.getDir("webview", Context.MODE_PRIVATE)
            if (appWebViewDir.exists()) {
                appWebViewDir.deleteRecursively()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                File(context.codeCacheDir, "WebView").deleteRecursively()
            }
            val cameraUploadsDir = File(context.cacheDir, "camera_uploads")
            if (cameraUploadsDir.exists()) {
                cameraUploadsDir.deleteRecursively()
            }
        } catch (_: Exception) {
        }
    }
}
