package com.ruangujianv2.vmkazp

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.ruangujianv2.vmkazp.data.ExamConfigManager
import com.ruangujianv2.vmkazp.databinding.ActivityExamWebviewBinding
import com.ruangujianv2.vmkazp.databinding.DialogPinInputBinding
import com.ruangujianv2.vmkazp.security.ExamSecurityHelper
import com.ruangujianv2.vmkazp.util.DeviceStatusHelper
import com.ruangujianv2.vmkazp.util.DeviceStatusSnapshot
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

class ExamWebViewActivity : AppCompatActivity() {

    private sealed class PendingCameraAction {
        data class WebRtcPermission(val request: PermissionRequest) : PendingCameraAction()
        data object TakePhotoForUpload : PendingCameraAction()
    }

    private lateinit var binding: ActivityExamWebviewBinding
    private lateinit var configManager: ExamConfigManager
    private lateinit var deviceStatusHelper: DeviceStatusHelper

    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastHonestyNotifyTimestampMs = 0L
    private var isInternalDialogShowing = false
    private var isLaunchingExternalFlow = false
    private var isExitingExam = false
    private var isOpeningSecuritySettings = false
    private var hasShownPinningSettingsHint = false
    private var isRequestingLockTask = false
    private var wasLockTaskPinned = false
    private var pendingHonestyNotify = false
    private val webViewTabs = mutableListOf<WebView>()
    private var activeTabIndex = 0
    private var isLiteMode = true
    private var hasUsedCameraInSession = false
    private var defaultMobileUserAgent: String? = null
    private val autoAdaptedUrls = mutableSetOf<String>()
    private var pendingLayoutInspectRunnable: Runnable? = null
    private var isInitialOverlayDismissed = false

    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCameraPhotoUri: Uri? = null
    private var pendingCameraPhotoFile: File? = null
    private var pendingCameraAction: PendingCameraAction? = null

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        isLaunchingExternalFlow = false
        val action = pendingCameraAction
        pendingCameraAction = null

        when (action) {
            is PendingCameraAction.WebRtcPermission -> {
                if (isGranted && !isFinishing && !isDestroyed) {
                    val grantable = action.request.resources
                        .filter { it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }
                        .toTypedArray()
                    if (grantable.isNotEmpty()) {
                        action.request.grant(grantable)
                    } else {
                        action.request.deny()
                    }
                } else {
                    action.request.deny()
                    if (!isGranted) {
                        Toast.makeText(this, R.string.camera_permission_denied, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            PendingCameraAction.TakePhotoForUpload -> {
                if (isGranted) {
                    launchCameraCaptureInternal()
                } else {
                    Toast.makeText(this, R.string.camera_permission_denied, Toast.LENGTH_SHORT).show()
                    deliverFileChooserResult(null)
                }
            }
            null -> Unit
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        isLaunchingExternalFlow = false
        val photoUri = pendingCameraPhotoUri
        val photoFile = pendingCameraPhotoFile
        pendingCameraPhotoUri = null
        pendingCameraPhotoFile = null

        if (success && photoUri != null) {
            deliverFileChooserResult(arrayOf(photoUri))
        } else {
            photoFile?.delete()
            deliverFileChooserResult(null)
        }
    }

    private val pickSinglePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        isLaunchingExternalFlow = false
        deliverFileChooserResult(uri?.let { arrayOf(it) })
    }

    private val pickMultiplePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        isLaunchingExternalFlow = false
        deliverFileChooserResult(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        isLaunchingExternalFlow = false
        deliverFileChooserResult(uri?.let { arrayOf(it) })
    }

    private val openMultipleDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        isLaunchingExternalFlow = false
        deliverFileChooserResult(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    private val hideHonestyBannerRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            binding.layoutHonestyBanner.visibility = View.GONE
        }
    }

    private val overlayFallbackRunnable = Runnable {
        dismissWebLoadingOverlay()
    }

    private val domReadyPollRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || isExitingExam || isInitialOverlayDismissed) return
            checkDomContentReadyAndDismissOverlay(activeWebView())
            if (!isInitialOverlayDismissed) {
                mainHandler.postDelayed(this, DOM_READY_POLL_INTERVAL_MS)
            }
        }
    }

    private val clearLockTaskRequestFlag = Runnable {
        isRequestingLockTask = false
        if (ExamSecurityHelper.isLockTaskActive(this)) {
            wasLockTaskPinned = true
        }
    }

    private val lockEnforceTicker = object : Runnable {
        override fun run() {
            if (isExitingExam || isFinishing || isDestroyed) return

            if (!isLaunchingExternalFlow) {
                val currentlyPinned = ExamSecurityHelper.isLockTaskActive(this@ExamWebViewActivity)
                if (currentlyPinned) {
                    wasLockTaskPinned = true
                    isRequestingLockTask = false
                } else if (wasLockTaskPinned && !isRequestingLockTask) {
                    handleCombinedNavigationUnpinExit()
                    return
                }
            }

            if (!isInternalDialogShowing && !isLaunchingExternalFlow) {
                if (!ExamSecurityHelper.isKeyboardVisible(this@ExamWebViewActivity) &&
                    ExamSecurityHelper.areSystemBarsVisible(this@ExamWebViewActivity)
                ) {
                    ExamSecurityHelper.enableImmersiveFullscreen(this@ExamWebViewActivity)
                }
                ExamSecurityHelper.setMaxScreenBrightness(this@ExamWebViewActivity)
            }
            updateSecurityBlockerOverlay()
            mainHandler.postDelayed(this, LOCK_CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ExamSecurityHelper.applyExamWindowProtections(this)
        super.onCreate(savedInstanceState)

        binding = ActivityExamWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configManager = ExamConfigManager(this)
        deviceStatusHelper = DeviceStatusHelper(this) { snapshot ->
            updateMiniStatusBar(snapshot)
        }
        ExamSecurityHelper.enableImmersiveFullscreen(this)
        ExamSecurityHelper.installSystemUiRelockListener(
            activity = this,
            shouldLockProvider = { !isExitingExam && !isInternalDialogShowing && !isLaunchingExternalFlow },
            onSystemBarPullAttempt = { notifyKeepHonesty(showBannerNow = true) }
        )

        setupCutoutSafeTopBarInsets()
        setupReloadTouchDelegate()
        setupBackNavigationLock()
        if (savedInstanceState == null) {
            ExamSecurityHelper.clearWebViewSessionData(this, null)
        }
        setupWebView()
        setupListeners()
        updateSecurityBlockerOverlay()

        loadExamPage()
    }

    override fun onStart() {
        super.onStart()
        deviceStatusHelper.start()
        mainHandler.removeCallbacks(lockEnforceTicker)
        mainHandler.postDelayed(lockEnforceTicker, LOCK_CHECK_INTERVAL_MS)
    }

    override fun onResume() {
        super.onResume()
        isOpeningSecuritySettings = false
        if (!isInternalDialogShowing && !isLaunchingExternalFlow) {
            if (!ExamSecurityHelper.isKeyboardVisible(this)) {
                ExamSecurityHelper.enableImmersiveFullscreen(this)
            }
            ExamSecurityHelper.setMaxScreenBrightness(this)
        }
        updateSecurityBlockerOverlay()

        if (!isLaunchingExternalFlow && wasLockTaskPinned &&
            !ExamSecurityHelper.isLockTaskActive(this) &&
            !isRequestingLockTask && !isExitingExam
        ) {
            handleCombinedNavigationUnpinExit()
            return
        }

        if (!isExitingExam && !isInternalDialogShowing && !isLaunchingExternalFlow) {
            ensureExamLockMode()
        }

        if (pendingHonestyNotify && !isExitingExam && !isInternalDialogShowing && !isLaunchingExternalFlow) {
            pendingHonestyNotify = false
            showHonestyNotification()
        }
    }

    override fun onStop() {
        super.onStop()
        deviceStatusHelper.stop()
        mainHandler.removeCallbacks(lockEnforceTicker)
        if (!isExitingExam && !isInternalDialogShowing && !isLaunchingExternalFlow &&
            !isOpeningSecuritySettings && !isRequestingLockTask &&
            !isChangingConfigurations && !isFinishing
        ) {
            notifyKeepHonesty(showBannerNow = false)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isLaunchingExternalFlow) {
            if (ExamSecurityHelper.isLockTaskActive(this)) {
                wasLockTaskPinned = true
                isRequestingLockTask = false
            } else if (wasLockTaskPinned && !isRequestingLockTask && !isExitingExam) {
                handleCombinedNavigationUnpinExit()
                return
            }
            if (!isInternalDialogShowing) {
                if (!ExamSecurityHelper.isKeyboardVisible(this)) {
                    ExamSecurityHelper.enableImmersiveFullscreen(this)
                }
                ExamSecurityHelper.setMaxScreenBrightness(this)
            }
            updateSecurityBlockerOverlay()
            if (pendingHonestyNotify && !isExitingExam && !isInternalDialogShowing) {
                pendingHonestyNotify = false
                showHonestyNotification()
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isExitingExam && !isInternalDialogShowing && !isLaunchingExternalFlow &&
            !isOpeningSecuritySettings && !isRequestingLockTask && !isChangingConfigurations
        ) {
            notifyKeepHonesty(showBannerNow = false)
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateSecurityBlockerOverlay()
        if (isInMultiWindowMode && !isExitingExam) {
            notifyKeepHonesty(showBannerNow = true)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        updateSecurityBlockerOverlay()
        if (isInPictureInPictureMode && !isExitingExam) {
            notifyKeepHonesty(showBannerNow = true)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ExamSecurityHelper.isBlockedKeyOrShortcut(event)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                notifyKeepHonesty(showBannerNow = true)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && ExamSecurityHelper.isBlockedKeyOrShortcut(event)) {
            notifyKeepHonesty(showBannerNow = true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        pendingLayoutInspectRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
        deliverFileChooserResult(null)
        (pendingCameraAction as? PendingCameraAction.WebRtcPermission)?.request?.deny()
        pendingCameraAction = null
        pendingCameraPhotoFile?.delete()
        pendingCameraPhotoFile = null
        pendingCameraPhotoUri = null

        if (!isChangingConfigurations) {
            ExamSecurityHelper.stopLockTaskSafely(this)
            webViewTabs.toList().forEach { tab ->
                ExamSecurityHelper.clearWebViewSessionData(this, tab)
                (tab.parent as? ViewGroup)?.removeView(tab)
                tab.destroy()
            }
            webViewTabs.clear()
        }
        super.onDestroy()
    }

    private fun ensureExamLockMode() {
        if (ExamSecurityHelper.isLockTaskActive(this)) {
            wasLockTaskPinned = true
            return
        }

        if (ExamSecurityHelper.isAppPinningExplicitlyDisabled(this)) {
            if (!hasShownPinningSettingsHint) {
                hasShownPinningSettingsHint = true
                showEnableAppPinningDialog()
            }
        } else {
            requestLockTaskMode()
        }
    }

    private fun requestLockTaskMode() {
        isRequestingLockTask = true
        mainHandler.removeCallbacks(clearLockTaskRequestFlag)
        ExamSecurityHelper.startLockTaskSafely(this)
        mainHandler.postDelayed(clearLockTaskRequestFlag, LOCK_TASK_PROMPT_GRACE_MS)
    }

    private fun suspendLockTaskForExternalFlow() {
        isLaunchingExternalFlow = true
        if (ExamSecurityHelper.isLockTaskActive(this)) {
            wasLockTaskPinned = false
            isRequestingLockTask = false
            ExamSecurityHelper.stopLockTaskSafely(this)
        }
    }

    private fun updateSecurityBlockerOverlay() {
        val isSingleWindow = ExamSecurityHelper.isSingleWindowMode(this)
        val containerVis = if (isSingleWindow) View.VISIBLE else View.INVISIBLE
        val blockerVis = if (isSingleWindow) View.GONE else View.VISIBLE

        if (binding.examWebViewContainer.visibility != containerVis) {
            binding.examWebViewContainer.visibility = containerVis
        }
        if (binding.layoutSplitScreenBlocker.visibility != blockerVis) {
            binding.layoutSplitScreenBlocker.visibility = blockerVis
            if (!isSingleWindow) {
                binding.tvBlockerTitle.setText(R.string.split_screen_blocked_title)
                binding.tvBlockerDesc.setText(R.string.split_screen_blocked_desc)
                binding.btnResumeFromBlocker.visibility = View.GONE
            }
        }
    }

    private fun setupCutoutSafeTopBarInsets() {
        val baseMarginPx = (12 * resources.displayMetrics.density).toInt()
        val bannerBaseTopPx = (14 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.examRoot) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val bottomOffset = maxOf(cutout.bottom, navBars.bottom)

            val exitLp = binding.btnExitExam.layoutParams as ViewGroup.MarginLayoutParams
            exitLp.bottomMargin = baseMarginPx + bottomOffset
            exitLp.marginStart = baseMarginPx + maxOf(cutout.left, navBars.left)
            binding.btnExitExam.layoutParams = exitLp

            val miniStatusLp = binding.layoutMiniStatusBar.layoutParams as ViewGroup.MarginLayoutParams
            miniStatusLp.topMargin = baseMarginPx + cutout.top
            miniStatusLp.marginStart = baseMarginPx + maxOf(cutout.left, navBars.left)
            binding.layoutMiniStatusBar.layoutParams = miniStatusLp

            val bannerLp = binding.layoutHonestyBanner.layoutParams as ViewGroup.MarginLayoutParams
            bannerLp.topMargin = bannerBaseTopPx + cutout.top
            binding.layoutHonestyBanner.layoutParams = bannerLp
            insets
        }
    }

    private fun setupReloadTouchDelegate() {
        binding.examRoot.post {
            val delegateRect = Rect()
            binding.btnWebReload.getHitRect(delegateRect)
            val parentRow = binding.btnWebReload.parent as? View ?: return@post
            val extraTouchPx = (10 * resources.displayMetrics.density).toInt()
            delegateRect.top -= extraTouchPx
            delegateRect.bottom += extraTouchPx
            delegateRect.left -= extraTouchPx
            delegateRect.right += extraTouchPx
            parentRow.touchDelegate = TouchDelegate(delegateRect, binding.btnWebReload)
        }
    }

    private fun updateMiniStatusBar(snapshot: DeviceStatusSnapshot) {
        if (isFinishing || isDestroyed) return

        val whiteColor = android.graphics.Color.WHITE
        val greenColor = ContextCompat.getColor(this, R.color.ruang_ujian_success_border)
        val amberColor = android.graphics.Color.parseColor("#FCD34D")
        val dangerColor = android.graphics.Color.parseColor("#FCA5A5")
        val mutedColor = android.graphics.Color.parseColor("#94A3B8")

        // Cellular Signal
        val hasCellular = !snapshot.isAirplaneMode &&
            (snapshot.isCellularConnected || snapshot.cellularLevel > 0)
        if (hasCellular) {
            binding.ivStatusSignal.setImageResource(R.drawable.ic_status_signal)
            val signalTint = when {
                snapshot.cellularLevel >= 3 -> greenColor
                snapshot.cellularLevel <= 1 -> amberColor
                else -> whiteColor
            }
            binding.ivStatusSignal.setColorFilter(signalTint)
            binding.tvStatusSignal.text =
                getString(R.string.status_signal_bars_format, snapshot.cellularLevel)
            binding.tvStatusSignal.setTextColor(whiteColor)
        } else {
            binding.ivStatusSignal.setImageResource(R.drawable.ic_status_signal_off)
            binding.ivStatusSignal.setColorFilter(mutedColor)
            binding.tvStatusSignal.setText(R.string.status_signal_off)
            binding.tvStatusSignal.setTextColor(mutedColor)
        }

        // Wi-Fi
        if (snapshot.isWifiConnected) {
            binding.ivStatusWifi.setImageResource(R.drawable.ic_status_wifi)
            binding.ivStatusWifi.setColorFilter(greenColor)
            binding.tvStatusWifi.setText(R.string.status_wifi_on)
            binding.tvStatusWifi.setTextColor(whiteColor)
        } else {
            binding.ivStatusWifi.setImageResource(R.drawable.ic_status_wifi_off)
            binding.ivStatusWifi.setColorFilter(mutedColor)
            binding.tvStatusWifi.setText(R.string.status_wifi_off)
            binding.tvStatusWifi.setTextColor(mutedColor)
        }

        // Battery
        binding.ivStatusBattery.setImageResource(
            if (snapshot.isCharging) {
                R.drawable.ic_status_battery_charging
            } else {
                R.drawable.ic_status_battery
            }
        )
        val batteryTint = when {
            snapshot.isCharging -> greenColor
            snapshot.batteryPercent <= 15 -> dangerColor
            snapshot.batteryPercent <= 25 -> amberColor
            else -> whiteColor
        }
        binding.ivStatusBattery.setColorFilter(batteryTint)
        binding.tvStatusBattery.text =
            getString(R.string.status_battery_format, snapshot.batteryPercent)
        binding.tvStatusBattery.setTextColor(
            if (snapshot.batteryPercent <= 15 && !snapshot.isCharging) dangerColor else whiteColor
        )
    }

    private fun setupBackNavigationLock() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                notifyKeepHonesty(showBannerNow = true)
            }
        })
    }

    private fun notifyKeepHonesty(showBannerNow: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHonestyNotifyTimestampMs < HONESTY_DEBOUNCE_MS) {
            return
        }
        lastHonestyNotifyTimestampMs = now

        Toast.makeText(this, R.string.msg_keep_honesty, Toast.LENGTH_SHORT).show()

        if (showBannerNow && hasWindowFocus()) {
            showHonestyNotification()
        } else {
            pendingHonestyNotify = true
        }
    }

    private fun showHonestyNotification() {
        if (isExitingExam || isFinishing || isDestroyed) return
        mainHandler.removeCallbacks(hideHonestyBannerRunnable)
        binding.layoutHonestyBanner.visibility = View.VISIBLE
        mainHandler.postDelayed(hideHonestyBannerRunnable, HONESTY_BANNER_DURATION_MS)
    }

    private fun activeWebView(): WebView {
        return webViewTabs.getOrElse(activeTabIndex) { binding.examWebView }
    }

    private fun setupWebView() {
        webViewTabs.clear()
        webViewTabs.add(binding.examWebView)
        activeTabIndex = 0
        configureWebView(binding.examWebView)
        binding.layoutWebLoading.visibility = View.VISIBLE
    }

    @Suppress("DEPRECATION")
    private fun applyBrowserModeSettings(webView: WebView) {
        webView.settings.apply {
            if (defaultMobileUserAgent == null) {
                defaultMobileUserAgent = userAgentString
                    ?.replace("; wv)", ")")
                    ?.replace("; wv;", ";")
                    ?.replace(Regex("\\s+Version/\\d+\\.\\d+"), "")
            }
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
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
                safeBrowsingEnabled = false
            }

            if (isLiteMode) {
                mediaPlaybackRequiresUserGesture = !hasUsedCameraInSession
                defaultMobileUserAgent?.let { userAgentString = it }
            } else {
                mediaPlaybackRequiresUserGesture = false
                userAgentString = DESKTOP_USER_AGENT
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(webView: WebView) {
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                cookieManager.setAcceptThirdPartyCookies(webView, true)
            }
        } catch (_: Exception) {
        }

        applyBrowserModeSettings(webView)

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (view != activeWebView()) return
                if (newProgress in 1..99) {
                    binding.webProgressBar.visibility = View.VISIBLE
                    binding.webProgressBar.progress = newProgress
                    if (newProgress >= 45 && !isInitialOverlayDismissed) {
                        startDomReadyPolling()
                    }
                } else {
                    binding.webProgressBar.visibility = View.GONE
                    if (newProgress >= 100) {
                        dismissWebLoadingOverlay()
                    }
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    if (request == null || isFinishing || isDestroyed || isExitingExam) {
                        request?.deny()
                        return@runOnUiThread
                    }
                    handleWebPermissionRequest(request)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                runOnUiThread {
                    val pending = pendingCameraAction as? PendingCameraAction.WebRtcPermission
                    if (pending != null && pending.request == request) {
                        pendingCameraAction = null
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (filePathCallback == null || isFinishing || isDestroyed || isExitingExam) {
                    return false
                }
                handleShowFileChooser(filePathCallback, fileChooserParams)
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val newTab = createTabWebView()
                addAndActivateTab(newTab)
                transport.webView = newTab
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (window != null) {
                    closeTab(window)
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return handleUrlNavigation(view, url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                return handleUrlNavigation(view, request?.url?.toString())
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view == activeWebView()) {
                    pendingLayoutInspectRunnable?.let { mainHandler.removeCallbacks(it) }
                    pendingLayoutInspectRunnable = null
                    binding.layoutWebError.visibility = View.GONE
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (view == activeWebView() && !isInitialOverlayDismissed) {
                    startDomReadyPolling()
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    request?.isForMainFrame == true &&
                    view == activeWebView()
                ) {
                    val code = errorResponse?.statusCode ?: 0
                    val requestUrl = request.url?.toString().orEmpty()
                    if (isLiteMode &&
                        (code == 403 || code == 406 || code == 415) &&
                        requestUrl.isNotBlank() &&
                        autoAdaptedUrls.add(requestUrl)
                    ) {
                        adaptToFullModeAndReload()
                        return
                    }
                    if (code == 404 || code == 410 || code >= 500) {
                        showWebErrorOverlay(isNotFound = (code == 404 || code == 410))
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M && view == activeWebView()) {
                    val desc = description.orEmpty()
                    val isAborted = desc.contains("ERR_ABORTED", ignoreCase = true)
                    if (!isAborted) {
                        val isNotFound = errorCode == ERROR_FILE_NOT_FOUND ||
                            desc.contains("ERR_FILE_NOT_FOUND", ignoreCase = true)
                        showWebErrorOverlay(isNotFound = isNotFound)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    request?.isForMainFrame == true &&
                    view == activeWebView()
                ) {
                    val desc = error?.description?.toString().orEmpty()
                    val isAborted = desc.contains("ERR_ABORTED", ignoreCase = true)
                    if (!isAborted) {
                        val isNotFound = error?.errorCode == ERROR_FILE_NOT_FOUND ||
                            desc.contains("ERR_FILE_NOT_FOUND", ignoreCase = true)
                        showWebErrorOverlay(isNotFound = isNotFound)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view == activeWebView()) {
                    binding.webProgressBar.visibility = View.GONE
                    dismissWebLoadingOverlay()
                    val finishedUrl = url?.trim().orEmpty()
                    if (isLiteMode &&
                        (finishedUrl.startsWith("http://") || finishedUrl.startsWith("https://"))
                    ) {
                        scheduleLiteLayoutInspection(view, finishedUrl)
                    }
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                if (view == null || isFinishing || isDestroyed) return true
                val crashedIndex = webViewTabs.indexOf(view)
                val wasActive = (view == activeWebView())
                (view.parent as? ViewGroup)?.removeView(view)
                try {
                    view.destroy()
                } catch (_: Exception) {
                }
                if (crashedIndex >= 0) {
                    val replacement = createTabWebView().apply {
                        visibility = if (wasActive) View.VISIBLE else View.GONE
                    }
                    webViewTabs[crashedIndex] = replacement
                    binding.examWebViewContainer.addView(replacement)
                }
                if (wasActive) {
                    showWebErrorOverlay(isNotFound = false)
                }
                return true
            }
        }
    }

    private fun handleWebPermissionRequest(request: PermissionRequest) {
        val requestsCamera = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
        if (!requestsCamera) {
            request.deny()
            return
        }

        hasUsedCameraInSession = true
        activeWebView().settings.mediaPlaybackRequiresUserGesture = false

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
            return
        }

        (pendingCameraAction as? PendingCameraAction.WebRtcPermission)?.request?.deny()
        pendingCameraAction = PendingCameraAction.WebRtcPermission(request)
        isLaunchingExternalFlow = true
        try {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        } catch (_: Exception) {
            isLaunchingExternalFlow = false
            pendingCameraAction = null
            request.deny()
        }
    }

    private fun handleShowFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ) {
        // Always complete any previous callback so WebView never stays blocked.
        deliverFileChooserResult(null)
        pendingFilePathCallback = filePathCallback

        val allowMultiple = fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val acceptTypes = fileChooserParams?.acceptTypes?.filterNotNull().orEmpty()
        val captureEnabled = fileChooserParams?.isCaptureEnabled == true

        if (captureEnabled) {
            startCameraCaptureFlow()
            return
        }

        showUploadSourceDialog(allowMultiple, acceptTypes)
    }

    private fun showUploadSourceDialog(allowMultiple: Boolean, acceptTypes: List<String>) {
        if (isFinishing || isDestroyed || isExitingExam) {
            deliverFileChooserResult(null)
            return
        }

        val normalizedTypes = normalizeMimeTypes(acceptTypes)
        val hasCamera = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        val imageOnlyRequested = normalizedTypes.isNotEmpty() &&
            normalizedTypes.all { it.startsWith("image/", ignoreCase = true) }

        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (hasCamera) {
            options += getString(R.string.upload_option_camera) to { startCameraCaptureFlow() }
        }
        options += getString(R.string.upload_option_gallery) to { launchPhotoPicker(allowMultiple) }
        if (!imageOnlyRequested) {
            options += getString(R.string.upload_option_document) to {
                launchDocumentPicker(allowMultiple, normalizedTypes)
            }
        }

        isInternalDialogShowing = true
        val labels = options.map { it.first }.toTypedArray()
        var choiceHandled = false

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.upload_chooser_title)
            .setItems(labels) { d, which ->
                choiceHandled = true
                isLaunchingExternalFlow = true
                d.dismiss()
                options[which].second.invoke()
            }
            .setNegativeButton(R.string.btn_cancel) { d, _ ->
                d.cancel()
            }
            .setOnCancelListener {
                if (!choiceHandled) {
                    deliverFileChooserResult(null)
                }
            }
            .setOnDismissListener {
                isInternalDialogShowing = false
                if (!choiceHandled) {
                    deliverFileChooserResult(null)
                }
                if (!isLaunchingExternalFlow && !isExitingExam) {
                    ExamSecurityHelper.enableImmersiveFullscreen(this)
                }
            }
            .create()

        dialog.show()
    }

    private fun startCameraCaptureFlow() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, R.string.camera_unavailable, Toast.LENGTH_SHORT).show()
            deliverFileChooserResult(null)
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            launchCameraCaptureInternal()
        } else {
            pendingCameraAction = PendingCameraAction.TakePhotoForUpload
            isLaunchingExternalFlow = true
            try {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            } catch (_: Exception) {
                isLaunchingExternalFlow = false
                pendingCameraAction = null
                Toast.makeText(this, R.string.camera_unavailable, Toast.LENGTH_SHORT).show()
                deliverFileChooserResult(null)
            }
        }
    }

    private fun launchCameraCaptureInternal() {
        try {
            val uploadDir = File(cacheDir, "camera_uploads").apply { mkdirs() }
            val photoFile = File.createTempFile("exam_photo_", ".jpg", uploadDir)
            val photoUri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                photoFile
            )
            pendingCameraPhotoFile = photoFile
            pendingCameraPhotoUri = photoUri
            suspendLockTaskForExternalFlow()
            takePictureLauncher.launch(photoUri)
        } catch (_: Exception) {
            isLaunchingExternalFlow = false
            pendingCameraPhotoFile?.delete()
            pendingCameraPhotoFile = null
            pendingCameraPhotoUri = null
            Toast.makeText(this, R.string.camera_unavailable, Toast.LENGTH_SHORT).show()
            deliverFileChooserResult(null)
        }
    }

    private fun launchPhotoPicker(allowMultiple: Boolean) {
        try {
            suspendLockTaskForExternalFlow()
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (allowMultiple) {
                pickMultiplePhotoLauncher.launch(request)
            } else {
                pickSinglePhotoLauncher.launch(request)
            }
        } catch (_: Exception) {
            isLaunchingExternalFlow = false
            Toast.makeText(this, R.string.file_picker_unavailable, Toast.LENGTH_SHORT).show()
            deliverFileChooserResult(null)
        }
    }

    private fun launchDocumentPicker(allowMultiple: Boolean, mimeTypes: List<String>) {
        val types = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes.toTypedArray()
        try {
            suspendLockTaskForExternalFlow()
            if (allowMultiple) {
                openMultipleDocumentsLauncher.launch(types)
            } else {
                openDocumentLauncher.launch(types)
            }
        } catch (_: Exception) {
            isLaunchingExternalFlow = false
            Toast.makeText(this, R.string.file_picker_unavailable, Toast.LENGTH_SHORT).show()
            deliverFileChooserResult(null)
        }
    }

    private fun normalizeMimeTypes(rawTypes: List<String>): List<String> {
        val result = mutableSetOf<String>()
        rawTypes
            .flatMap { it.split(",") }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .forEach { token ->
                when {
                    token.contains("/") -> result += token
                    token == ".jpg" || token == ".jpeg" || token == ".png" ||
                        token == ".webp" || token == ".gif" || token == ".heic" -> result += "image/*"
                    token == ".pdf" -> result += "application/pdf"
                    else -> result += "*/*"
                }
            }
        return result.toList()
    }

    private fun deliverFileChooserResult(uris: Array<Uri>?) {
        val callback = pendingFilePathCallback ?: return
        pendingFilePathCallback = null
        try {
            callback.onReceiveValue(uris)
        } catch (_: Exception) {
        }
    }

    private fun createTabWebView(): WebView {
        return WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            configureWebView(this)
        }
    }

    private fun addAndActivateTab(tab: WebView) {
        if (webViewTabs.size >= MAX_HIDDEN_TABS && webViewTabs.size > 1) {
            val oldestExtraTab = webViewTabs[1]
            webViewTabs.removeAt(1)
            binding.examWebViewContainer.removeView(oldestExtraTab)
            oldestExtraTab.stopLoading()
            oldestExtraTab.clearHistory()
            oldestExtraTab.destroy()
            if (activeTabIndex > 1) {
                activeTabIndex--
            } else if (activeTabIndex == 1) {
                activeTabIndex = 0
            }
        }
        binding.examWebViewContainer.addView(tab)
        webViewTabs.add(tab)
        switchToTab(webViewTabs.lastIndex)
    }

    private fun switchToTab(index: Int) {
        if (index !in webViewTabs.indices) return
        activeTabIndex = index
        webViewTabs.forEachIndexed { idx, tab ->
            tab.visibility = if (idx == index) View.VISIBLE else View.GONE
        }
        binding.layoutWebError.visibility = View.GONE
        binding.webProgressBar.visibility = View.GONE
    }

    private fun closeTab(tab: WebView) {
        val removeIndex = webViewTabs.indexOf(tab)
        if (removeIndex < 0 || webViewTabs.size <= 1) return

        webViewTabs.removeAt(removeIndex)
        binding.examWebViewContainer.removeView(tab)
        tab.stopLoading()
        tab.clearHistory()
        tab.destroy()

        val nextIndex = when {
            activeTabIndex == removeIndex -> (removeIndex - 1).coerceAtLeast(0)
            activeTabIndex > removeIndex -> activeTabIndex - 1
            else -> activeTabIndex
        }.coerceIn(0, webViewTabs.lastIndex)

        switchToTab(nextIndex)
    }

    private fun handleUrlNavigation(view: WebView?, url: String?): Boolean {
        val trimmed = url?.trim()
        if (trimmed.isNullOrBlank()) return true

        if (trimmed.equals("about:blank", ignoreCase = true) ||
            trimmed.startsWith("blob:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            return false
        }

        val parsed = Uri.parse(trimmed)
        val scheme = parsed.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") {
            return false
        }

        if (scheme == "intent") {
            try {
                val intent = Intent.parseUri(trimmed, Intent.URI_INTENT_SCHEME)
                val fallbackUrl = intent.getStringExtra("browser_fallback_url")?.trim()
                val targetUrl = when {
                    !fallbackUrl.isNullOrBlank() && isHttpOrHttps(fallbackUrl) -> fallbackUrl
                    !intent.dataString.isNullOrBlank() && isHttpOrHttps(intent.dataString!!) ->
                        intent.dataString!!.trim()
                    else -> null
                }
                if (targetUrl != null) {
                    view?.loadUrl(targetUrl)
                }
            } catch (_: Exception) {
            }
            return true
        }

        return true
    }

    private fun isHttpOrHttps(url: String): Boolean {
        val scheme = Uri.parse(url).scheme?.lowercase()
        return scheme == "http" || scheme == "https"
    }

    private fun showWebLoadingOverlay() {
        isInitialOverlayDismissed = false
        binding.layoutWebLoading.visibility = View.VISIBLE
        mainHandler.removeCallbacks(domReadyPollRunnable)
        mainHandler.removeCallbacks(overlayFallbackRunnable)
        mainHandler.postDelayed(overlayFallbackRunnable, LOADING_OVERLAY_MAX_WAIT_MS)
    }

    private fun startDomReadyPolling() {
        if (isInitialOverlayDismissed) return
        mainHandler.removeCallbacks(domReadyPollRunnable)
        mainHandler.post(domReadyPollRunnable)
    }

    private fun dismissWebLoadingOverlay() {
        isInitialOverlayDismissed = true
        mainHandler.removeCallbacks(domReadyPollRunnable)
        mainHandler.removeCallbacks(overlayFallbackRunnable)
        if (!isFinishing && !isDestroyed && binding.layoutWebLoading.visibility != View.GONE) {
            binding.layoutWebLoading.visibility = View.GONE
        }
    }

    private fun checkDomContentReadyAndDismissOverlay(view: WebView?) {
        if (view == null || view != activeWebView() || isInitialOverlayDismissed) return
        view.evaluateJavascript(DOM_READY_CHECK_JS) { result ->
            if (!isFinishing && !isDestroyed && result?.contains("ready") == true) {
                dismissWebLoadingOverlay()
            }
        }
    }

    private fun showWebErrorOverlay(isNotFound: Boolean) {
        dismissWebLoadingOverlay()
        if (isNotFound) {
            binding.tvWebErrorTitle.setText(R.string.exam_error_not_found_title)
            binding.tvWebErrorDesc.setText(R.string.exam_error_not_found_desc)
        } else {
            binding.tvWebErrorTitle.setText(R.string.exam_error_title)
            binding.tvWebErrorDesc.setText(R.string.exam_error_desc)
        }
        val canNavigateBack = activeWebView().canGoBack() || activeTabIndex > 0
        binding.btnErrorGoBack.visibility = if (canNavigateBack) View.VISIBLE else View.GONE
        binding.layoutWebError.visibility = View.VISIBLE
    }

    private fun navigateWebBack() {
        binding.layoutWebError.visibility = View.GONE
        val current = activeWebView()
        if (current.canGoBack()) {
            current.goBack()
        } else if (activeTabIndex > 0) {
            closeTab(current)
        }
    }

    private fun reloadActiveWebView() {
        binding.layoutWebError.visibility = View.GONE
        showWebLoadingOverlay()
        val current = activeWebView()
        val currentUrl = current.url?.trim()
        if (currentUrl.isNullOrBlank() || currentUrl == "about:blank") {
            current.loadUrl(configManager.getConfig().examUrl)
        } else {
            current.reload()
        }
    }

    private fun scheduleLiteLayoutInspection(webView: WebView, pageUrl: String) {
        pendingLayoutInspectRunnable?.let { mainHandler.removeCallbacks(it) }
        val inspectRunnable = Runnable {
            pendingLayoutInspectRunnable = null
            if (isFinishing || isDestroyed || isExitingExam) return@Runnable
            if (webView != activeWebView() || !isLiteMode) return@Runnable

            webView.evaluateJavascript(AUTO_LAYOUT_INSPECT_JS) { rawResult ->
                if (isFinishing || isDestroyed || isExitingExam) return@evaluateJavascript
                val result = rawResult?.trim()?.removeSurrounding("\"")
                if ((result == "clipped" || result == "overflow") &&
                    webView == activeWebView() &&
                    isLiteMode &&
                    autoAdaptedUrls.add(pageUrl)
                ) {
                    adaptToFullModeAndReload()
                }
            }
        }
        pendingLayoutInspectRunnable = inspectRunnable
        mainHandler.postDelayed(inspectRunnable, LAYOUT_INSPECT_DELAY_MS)
    }

    private fun adaptToFullModeAndReload() {
        if (!isLiteMode) return
        isLiteMode = false
        webViewTabs.forEach { tab ->
            applyBrowserModeSettings(tab)
        }
        binding.layoutWebError.visibility = View.GONE
        showWebLoadingOverlay()
        val current = activeWebView()
        val targetUrl = current.url?.trim()?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: configManager.getConfig().examUrl.trim()
        current.loadUrl(targetUrl)
    }

    private fun setupListeners() {
        binding.btnExitExam.setOnClickListener {
            showExitPinDialog()
        }

        binding.btnWebReload.setOnClickListener {
            reloadActiveWebView()
        }

        binding.btnErrorGoBack.setOnClickListener {
            navigateWebBack()
        }

        binding.btnRetryWeb.setOnClickListener {
            reloadActiveWebView()
        }

        binding.btnErrorExamHome.setOnClickListener {
            loadExamPage()
        }

        binding.btnResumeFromBlocker.setOnClickListener {
            ExamSecurityHelper.enableImmersiveFullscreen(this)
            updateSecurityBlockerOverlay()
        }
    }

    private fun loadExamPage() {
        binding.layoutWebError.visibility = View.GONE
        showWebLoadingOverlay()
        val examUrl = configManager.getConfig().examUrl.trim()
        activeWebView().loadUrl(examUrl)
    }

    private fun showEnableAppPinningDialog() {
        if (isExitingExam || isInternalDialogShowing || isFinishing || isDestroyed) return
        isInternalDialogShowing = true

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pinning_dialog_title)
            .setMessage(R.string.pinning_dialog_message)
            .setCancelable(false)
            .setNegativeButton(R.string.btn_continue_standard_lock, null)
            .setPositiveButton(R.string.btn_open_security_settings) { _, _ ->
                isOpeningSecuritySettings = true
                try {
                    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (_: Exception) {
                    }
                }
            }
            .create()

        dialog.setOnDismissListener {
            isInternalDialogShowing = false
            ExamSecurityHelper.enableImmersiveFullscreen(this)
        }

        dialog.show()
    }

    private fun showExitPinDialog() {
        if (isExitingExam || isInternalDialogShowing || isFinishing || isDestroyed) return
        isInternalDialogShowing = true

        val dialogBinding = DialogPinInputBinding.inflate(LayoutInflater.from(this))
        dialogBinding.tvDialogSubtitle.text = getString(R.string.dialog_exit_pin_subtitle)
        dialogBinding.tilPinInput.hint = getString(R.string.hint_exit_pin)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_exit_pin_title)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.btn_exit_confirm, null)
            .create()

        dialog.setOnShowListener {
            val confirmButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val attemptExit = {
                val inputPin = dialogBinding.etPinInput.text?.toString().orEmpty()
                when {
                    inputPin.isBlank() -> {
                        dialogBinding.tilPinInput.error = getString(R.string.error_pin_empty)
                    }
                    configManager.verifyExitPin(inputPin) -> {
                        dialogBinding.tilPinInput.error = null
                        isExitingExam = true
                        dialog.dismiss()
                        finishExamAndClearCache()
                    }
                    else -> {
                        dialogBinding.tilPinInput.error = getString(R.string.error_exit_pin_wrong)
                        dialogBinding.etPinInput.text?.clear()
                    }
                }
            }

            confirmButton.setOnClickListener { attemptExit() }
            dialogBinding.etPinInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    attemptExit()
                    true
                } else {
                    false
                }
            }
        }

        dialog.setOnDismissListener {
            isInternalDialogShowing = false
            if (!isExitingExam) {
                ExamSecurityHelper.enableImmersiveFullscreen(this)
            }
        }

        dialog.show()
    }

    private fun handleCombinedNavigationUnpinExit() {
        if (isExitingExam || isFinishing || isDestroyed) return
        isExitingExam = true
        wasLockTaskPinned = false
        finishExamAndClearCache()
    }

    private fun finishExamAndClearCache() {
        mainHandler.removeCallbacksAndMessages(null)
        deliverFileChooserResult(null)
        ExamSecurityHelper.stopLockTaskSafely(this)
        webViewTabs.toList().forEach { tab ->
            ExamSecurityHelper.clearWebViewSessionData(this, tab)
        }

        val completedIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_EXAM_COMPLETED, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(completedIntent)
        finish()
    }

    companion object {
        private const val HONESTY_DEBOUNCE_MS = 1000L
        private const val HONESTY_BANNER_DURATION_MS = 2500L
        private const val LOCK_CHECK_INTERVAL_MS = 500L
        private const val LOCK_TASK_PROMPT_GRACE_MS = 3000L
        private const val LAYOUT_INSPECT_DELAY_MS = 500L
        private const val DOM_READY_POLL_INTERVAL_MS = 200L
        private const val LOADING_OVERLAY_MAX_WAIT_MS = 8000L
        private const val MAX_HIDDEN_TABS = 10
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val DOM_READY_CHECK_JS =
            "(function(){try{var r=document.getElementById('root');if(r&&r.childElementCount>0)return 'ready';var b=document.body;if(b&&(b.querySelector('input,button,form,h1,h2,img')||(b.innerText&&b.innerText.trim().length>10)))return 'ready';}catch(e){}return 'pending';})();"
        private const val AUTO_LAYOUT_INSPECT_JS = """
            (function() {
                try {
                    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                    if (vw <= 0) return 'ok';
                    var vp = document.querySelector('meta[name="viewport"]');
                    var hasDeviceViewport = vp && /width\s*=\s*device-width/i.test(vp.getAttribute('content') || '');
                    var sw = document.documentElement ? document.documentElement.scrollWidth : 0;
                    if (hasDeviceViewport && sw <= vw * 1.15) return 'ok';
                    if (sw > vw + 24) return 'overflow';

                    var imgs = document.querySelectorAll('img');
                    for (var i = 0; i < imgs.length; i++) {
                        var img = imgs[i];
                        var imgStyle = window.getComputedStyle(img);
                        if (imgStyle && (imgStyle.visibility === 'hidden' || imgStyle.display === 'none' || imgStyle.opacity === '0')) continue;
                        var rect = img.getBoundingClientRect();
                        if (rect.width <= 0 || rect.height <= 0) continue;
                        if (rect.left >= vw || rect.right <= 0) continue;
                        var isSmall = img.naturalWidth > 0 && img.naturalWidth <= 160 && rect.width <= 160;
                        if (rect.right > vw + 12 || rect.left < -12) {
                            return 'clipped';
                        }
                        if (!isSmall) {
                            var p = img.parentElement;
                            for (var d = 0; d < 4 && p; d++, p = p.parentElement) {
                                var style = window.getComputedStyle(p);
                                if (style && (style.overflowX === 'hidden' || style.overflowX === 'clip')) {
                                    var pr = p.getBoundingClientRect();
                                    if (rect.right > pr.right + 8 || rect.left < pr.left - 8 || p.scrollWidth > p.clientWidth + 16) {
                                        return 'clipped';
                                    }
                                }
                            }
                        }
                    }

                    var frames = document.querySelectorAll('iframe');
                    for (var j = 0; j < frames.length; j++) {
                        var fr = frames[j].getBoundingClientRect();
                        if (fr.width > 0 && fr.height > 0 && fr.left < vw && fr.right > 0 && (fr.right > vw + 12 || fr.left < -12)) {
                            return 'overflow';
                        }
                    }
                    return 'ok';
                } catch (e) {
                    return 'ok';
                }
            })();
        """
    }
}
