package com.agy.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Window
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.agy.bridge.AndroidBridge
import com.agy.core.BatteryOptimizationHelper
import com.agy.core.CoreRuntimeState
import com.agy.core.CoreServiceLauncher
import com.agy.core.McpHealthMonitor
import com.agy.core.WakeLockHolder
import com.agy.gateway.handlers.NotificationHandler
import com.agy.log.CrashlyticsReporter
import com.agy.oauth.OAuthManager
import com.agy.runtime.RuntimeManager
import com.agy.runtime.RuntimePaths
import com.agy.shell.RootBridge
import com.agy.shell.ShizukuBridge
import com.agy.theme.ThemeManager
import com.agy.ui.download.FileDownloader
import com.agy.ui.lifecycle.AppLifecycle
import com.agy.ui.lifecycle.BackNavigator
import com.agy.ui.lifecycle.ThemeRefresher
import com.agy.ui.splash.SplashController
import com.agy.ui.splash.SplashRetryListener
import com.agy.ui.webview.AgyWebChromeClient
import com.agy.ui.webview.DesktopModePrefs
import com.agy.ui.webview.TextZoomPrefs
import com.agy.ui.webview.WebViewHost
import com.agy.util.DocumentsContractHelper
import com.agy.util.SensitiveDataRedactor
import com.agy.util.ViewParams
import org.json.JSONObject
import java.io.File

/**
 * Activity host: builds the WebView, starts CoreServerService, shows the
 * three-dot splash until the core UI has rendered, and wires theming/OAuth.
 * All logic lives in the helper classes; this only wires them and polls.
 */
open class MainActivity :
    Activity(),
    WebViewHost.Listener,
    AgyWebChromeClient.FileChooserCallback {

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermissionRequest: PermissionRequest? = null

    private var themeManager: ThemeManager? = null
    private var oauthManager: OAuthManager? = null
    private var runtimeManager: RuntimeManager? = null
    private var shizukuBridge: ShizukuBridge? = null
    private var rootBridge: RootBridge? = null
    private var androidBridge: AndroidBridge? = null
    private var webViewHost: WebViewHost? = null
    private var splash: SplashController? = null
    private var rootLayout: FrameLayout? = null

    private var appLoaded = false
    private var mainFrameLoadError = false
    private var activityResumed = false
    private var loadedGeneration = -1
    private var splashDeadline = 0L
    private var backgroundedAtMs = 0L
    private var wasStopped = false
    private var pendingHostResume = false
    private var pendingResumeBackgroundMs = 0L
    private var pendingResumeWasStopped = false
    private var pendingNotificationConversationId: String? = null
    private var notificationPermissionPrompted = false
    private var lastAppliedTheme: String? = null
    private var lastSystemTheme: String? = null
    private var destroying = false

    private val handler = Handler(Looper.getMainLooper())

    private val dispatchPendingHostResume = Runnable { flushPendingHostResume() }

    private fun flushPendingHostResume() {
        if (!pendingHostResume) {
            return
        }
        pendingHostResume = false
        backgroundedAtMs = 0L
        wasStopped = false
        handler.removeCallbacks(dispatchPendingHostResume)
        if (!activityResumed || !appLoaded || webViewHost == null) {
            return
        }
        val wv = webViewHost?.getWebView() ?: return
        AppLifecycle.notifyHostResume(wv, pendingResumeBackgroundMs, pendingResumeWasStopped)
    }

    private val splashWatchdog = Runnable {
        if (!destroying && appLoaded && !mainFrameLoadError && splash != null && !splash!!.isFatalShown()) {
            Log.w(TAG, "watchdog: auto-dismissing splash after timeout")
            dismissSplash()
        }
    }

    private val coreStateCallback = Runnable {
        if (destroying) {
            return@Runnable
        }
        handler.post {
            if (!destroying && activityResumed) {
                watchCore()
            }
        }
    }

    private val notifyWebViewNetworkOnline = Runnable {
        if (!appLoaded || webViewHost == null) {
            return@Runnable
        }
        val wv = webViewHost?.getWebView() ?: return@Runnable
        try {
            wv.evaluateJavascript(
                "(function(){ try { " +
                    "window.dispatchEvent(new CustomEvent('agy:network-online')); " +
                    "window.dispatchEvent(new Event('online')); " +
                    "} catch(e){} })();",
                null
            )
        } catch (e: Exception) {
            Log.w(TAG, "failed to dispatch network-online to webView", e)
        }
    }

    /**
     * Runs during core startup/restart until the UI is loaded; once steady-state
     * is reached, updates arrive via [CoreRuntimeState.setStateListener].
     */
    private val pollServer: Runnable = object : Runnable {
        override fun run() {
            watchCore()
            if (activityResumed && (!appLoaded || CoreRuntimeState.restarting)) {
                handler.postDelayed(this, POLL_STARTUP_INTERVAL_MS)
            }
        }
    }

    private fun watchCore() {
        val currentSplash = splash ?: return
        val error = CoreRuntimeState.lastError
        if (error != null) {
            if (CoreRuntimeState.restarting) {
                currentSplash.showTransient(error)
            } else {
                currentSplash.showFatalError(error)
            }
            return
        }
        if (CoreRuntimeState.serverUrl != null && webViewHost != null) {
            val generation = CoreRuntimeState.readyGeneration
            if (!appLoaded || (loadedGeneration > 0 && generation != loadedGeneration)) {
                appLoaded = true
                mainFrameLoadError = false
                loadedGeneration = generation
                currentSplash.clearFatal()
                if (generation > 1) {
                    currentSplash.showLoading()
                }
                webViewHost?.loadApp()
                handler.removeCallbacks(splashWatchdog)
                handler.postDelayed(splashWatchdog, 10000)
            }
            return
        }
        if (!appLoaded && CoreRuntimeState.serverUrl == null && !currentSplash.isFatalShown() &&
            System.currentTimeMillis() > splashDeadline
        ) {
            currentSplash.showFatalError("core did not start within ${SPLASH_TIMEOUT_MS / 1000}s")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivity = this
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )

        val theme = ThemeManager(this)
        themeManager = theme
        theme.applyToActivity(this)
        CrashlyticsReporter.init(this)

        val oauth = OAuthManager()
        oauthManager = oauth
        val runtime = RuntimeManager(this)
        runtimeManager = runtime
        val shizuku = ShizukuBridge(this)
        shizukuBridge = shizuku
        val root = RootBridge.getShared(this)
        rootBridge = root
        root.probeAsync(false)
        val bridge = AndroidBridge(this, runtime, shizuku, root, theme)
        androidBridge = bridge
        bridge.setActivity(this)
        val container = FrameLayout(this).apply {
            setBackgroundColor(theme.getBackgroundColor())
        }
        rootLayout = container
        setContentView(container)

        val splashController = SplashController(this, theme, container).apply {
            setRetryListener(SplashRetryListener { retryCore() })
            loadInitial()
        }
        splash = splashController

        try {
            val host = WebViewHost(this, theme, oauth, bridge, this).apply {
                setListener(this@MainActivity)
            }
            webViewHost = host
            container.addView(host.getWebView(), 0, ViewParams.full())
        } catch (t: Throwable) {
            Log.e(TAG, "WebView initialization failed", t)
            splashController.showFatalError(
                "System WebView failed to initialize: ${t.message ?: t.javaClass.simpleName}"
            )
            return
        }

        splashController.installExitAnimation(this)

        splashDeadline = System.currentTimeMillis() + SPLASH_TIMEOUT_MS
        CoreRuntimeState.setStateListener(coreStateCallback)
        FileDownloader.pruneStalePendingBlobsAsync(this)
        NotificationHandler.ensureChannels(this)
        captureNotificationIntent(intent)
        requestAppPermissions()

        startCoreService()
    }

    private fun startCoreService() {
        try {
            CoreServiceLauncher.start(this)
        } catch (e: Exception) {
            showFatalError("cannot start core service: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Keep the splash visible and replace it with a readable failure message. */
    fun showFatalError(message: String?) {
        splash?.showFatalError(message)
    }

    /** Retry re-runs install + start: stop the service, then start it again. */
    private fun retryCore() {
        val currentSplash = splash
        currentSplash?.clearFatal()
        appLoaded = false
        mainFrameLoadError = false
        loadedGeneration = -1
        splashDeadline = System.currentTimeMillis() + SPLASH_TIMEOUT_MS
        currentSplash?.showLoading()
        CoreServiceLauncher.stop(this)
        try {
            val rt = runtimeManager
            if (rt != null) {
                val marker = File(rt.getRuntimeDir(), RuntimePaths.RUNTIME_MARKER)
                if (marker.exists()) {
                    marker.delete()
                }
            }
        } catch (_: Exception) {
        }
        handler.postDelayed({ startCoreService() }, 400)
    }

    /** Restart CoreServerService in place without clearing runtime extraction marker. */
    fun relaunchCore() {
        val currentSplash = splash
        currentSplash?.clearFatal()
        appLoaded = false
        mainFrameLoadError = false
        loadedGeneration = -1
        splashDeadline = System.currentTimeMillis() + SPLASH_TIMEOUT_MS
        currentSplash?.showLoading()
        CoreServiceLauncher.stop(this)
        handler.removeCallbacks(pollServer)
        handler.postDelayed({
            startCoreService()
            handler.post(pollServer)
        }, 400)
    }

    /**
     * Page load finished, but the Web UI has NOT necessarily painted yet (the
     * app bundle is large), so the splash is NOT dismissed here. Dismissal is
     * driven by web/patches/startup_ready.js -> AndroidBridge.onUiReady().
     */
    override fun onPageFinished(url: String?) {
        Log.i(TAG, "onPageFinished ${SensitiveDataRedactor.safeUrl(url)}")
    }

    override fun onMainFrameError(message: String?) {
        handler.post {
            if (destroying) {
                return@post
            }
            mainFrameLoadError = true
            handler.removeCallbacks(splashWatchdog)
            splash?.showFatalError(message)
        }
    }

    override fun onRenderProcessGone(didCrash: Boolean) {
        handler.post {
            if (destroying || isFinishing ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed)
            ) {
                return@post
            }
            Log.w(TAG, "Recreating WebView after renderer termination (didCrash=$didCrash)")
            WakeLockHolder.getShared().setTagHeld(this@MainActivity, "js_agent_turn", false)
            pendingHostResume = false
            backgroundedAtMs = 0L
            wasStopped = false
            handler.removeCallbacks(dispatchPendingHostResume)
            handler.removeCallbacks(notifyWebViewNetworkOnline)
            handler.removeCallbacks(splashWatchdog)
            webViewHost?.getWebView()?.let { old ->
                rootLayout?.removeView(old)
                destroyWebViewInstance(old)
            }
            val theme = themeManager
            val oauth = oauthManager
            val bridge = androidBridge
            if (theme == null || oauth == null || bridge == null) {
                return@post
            }
            try {
                val host = WebViewHost(this@MainActivity, theme, oauth, bridge, this@MainActivity).apply {
                    setListener(this@MainActivity)
                }
                webViewHost = host
                rootLayout?.addView(host.getWebView(), 0, ViewParams.full())
            } catch (t: Throwable) {
                Log.e(TAG, "WebView recreation failed", t)
                webViewHost = null
                splash?.showFatalError(
                    "System WebView failed to recover: ${t.message ?: t.javaClass.simpleName}"
                )
                return@post
            }
            appLoaded = false
            mainFrameLoadError = false
            loadedGeneration = -1
            lastAppliedTheme = null
            lastSystemTheme = null
            splash?.showLoading()
            watchCore()
        }
    }

    /** Idempotent; called by AndroidBridge.onUiReady() on the main thread. */
    fun dismissSplash() {
        Log.i(TAG, "dismissSplash: fading out splashView (280ms)")
        splash?.dismiss()
        flushPendingNotificationConversation()
        UpdateChecker.checkOnLaunch(this)
    }

    fun isDesktopMode(): Boolean {
        return webViewHost?.isDesktopMode() ?: DesktopModePrefs.isDesktopMode(this)
    }

    fun setDesktopMode(enabled: Boolean) {
        val host = webViewHost
        if (host != null) {
            host.setDesktopMode(enabled)
        } else {
            DesktopModePrefs.setDesktopMode(this, enabled)
        }
    }

    fun getTextZoom(): Int {
        return webViewHost?.getTextZoom() ?: TextZoomPrefs.getTextZoom(this)
    }

    fun setTextZoom(zoom: Int) {
        val host = webViewHost
        if (host != null) {
            host.setTextZoom(zoom)
        } else {
            TextZoomPrefs.setTextZoom(this, zoom)
        }
    }

    fun getWebView(): WebView? = webViewHost?.getWebView()

    /** Called from NetworkMonitorHolder when connectivity recovers from offline. */
    fun notifyNetworkRecovered() {
        handler.removeCallbacks(notifyWebViewNetworkOnline)
        handler.postDelayed(notifyWebViewNetworkOnline, NETWORK_NOTIFY_DEBOUNCE_MS)
    }

    override fun onDestroy() {
        destroying = true
        activityResumed = false
        sInForeground = false
        pendingHostResume = false
        CoreRuntimeState.setStateListener(null)
        if (activeActivity === this) {
            activeActivity = null
        }
        handler.removeCallbacks(dispatchPendingHostResume)
        handler.removeCallbacks(notifyWebViewNetworkOnline)
        handler.removeCallbacks(splashWatchdog)
        WakeLockHolder.getShared().setTagHeld(this, "ui_foreground", false)
        WakeLockHolder.getShared().setTagHeld(this, "js_agent_turn", false)
        splash?.destroy()
        FileDownloader.clearPendingTask()
        AppLifecycle.destroy(handler)
        androidBridge?.setActivity(null)
        rootLayout?.removeAllViews()
        destroyWebViewInstance(webViewHost?.getWebView())
        pendingPermissionRequest?.let { req ->
            try {
                req.deny()
            } catch (_: Throwable) {
            }
            pendingPermissionRequest = null
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppLifecycle.trimMemory(level, handler, webViewHost)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureNotificationIntent(intent)
        oauthManager?.handleDeepLink(this, intent, null)
    }

    private fun captureNotificationIntent(intent: Intent?) {
        if (intent == null) {
            return
        }
        val convId = intent.getStringExtra(NotificationHandler.EXTRA_CONVERSATION_ID)
        if (convId != null && convId.trim().isNotEmpty()) {
            pendingNotificationConversationId = convId.trim()
            intent.removeExtra(NotificationHandler.EXTRA_CONVERSATION_ID)
            flushPendingNotificationConversation()
        }
    }

    private fun flushPendingNotificationConversation() {
        val convId = pendingNotificationConversationId
        if (convId == null || !appLoaded || webViewHost == null) {
            return
        }
        val wv = webViewHost?.getWebView() ?: return
        pendingNotificationConversationId = null
        wv.post {
            try {
                val js = "(function(id){ try { " +
                    "if (typeof window.__agOpenNotificationConversation === 'function') { " +
                    "window.__agOpenNotificationConversation(id); " +
                    "} else { " +
                    "window.__AG_PENDING_NOTIFICATION_CONV_ID__ = id; " +
                    "} } catch(e){} })(" + JSONObject.quote(convId) + ");"
                wv.evaluateJavascript(js, null)
            } catch (e: Exception) {
                Log.w(TAG, "failed to dispatch notification conversationId", e)
            }
        }
    }

    private fun notifyWebViewForegroundState(inForeground: Boolean) {
        val wv = webViewHost?.getWebView() ?: return
        try {
            wv.evaluateJavascript(
                "(function(){ try { window.__AG_HOST_IN_FOREGROUND__=" +
                    (if (inForeground) "true" else "false") +
                    "; } catch(e){} })();",
                null
            )
        } catch (_: Exception) {
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshTheme(newConfig)
    }

    override fun onPause() {
        activityResumed = false
        sInForeground = false
        pendingHostResume = false
        handler.removeCallbacks(pollServer)
        handler.removeCallbacks(dispatchPendingHostResume)
        if (appLoaded && backgroundedAtMs == 0L) {
            backgroundedAtMs = SystemClock.elapsedRealtime()
        }
        WakeLockHolder.getShared().setTagHeld(this, "ui_foreground", false)
        WakeLockHolder.getShared().renewLease(this, WakeLockHolder.PAUSE_GRACE_LEASE_MS)
        notifyWebViewForegroundState(false)
        webViewHost?.let { AppLifecycle.pause(it.getWebView()) }
        super.onPause()
    }

    override fun onStop() {
        sInForeground = false
        notifyWebViewForegroundState(false)
        if (appLoaded) {
            wasStopped = true
            if (backgroundedAtMs == 0L) {
                backgroundedAtMs = SystemClock.elapsedRealtime()
            }
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        sInForeground = true
        activeActivity = this
        WakeLockHolder.getShared().setTagHeld(this, "ui_foreground", true)
        notifyWebViewForegroundState(true)
        webViewHost?.let { AppLifecycle.resume(it.getWebView()) }
        if (appLoaded && backgroundedAtMs > 0L) {
            val elapsedMs = maxOf(0L, SystemClock.elapsedRealtime() - backgroundedAtMs)
            val stopped = wasStopped
            backgroundedAtMs = 0L
            wasStopped = false
            pendingResumeBackgroundMs = elapsedMs
            pendingResumeWasStopped = stopped
            pendingHostResume = true
            handler.removeCallbacks(dispatchPendingHostResume)
            handler.postDelayed(dispatchPendingHostResume, HOST_RESUME_FALLBACK_DELAY_MS)
            McpHealthMonitor.triggerRecovery(applicationContext, false)
        }
        if (appLoaded) {
            BatteryOptimizationHelper.maybePromptOnce(this)
        }
        flushPendingNotificationConversation()
        maybeRequestPostNotifications()
        refreshTheme()
        handler.removeCallbacks(pollServer)
        handler.post(pollServer)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && activityResumed && pendingHostResume) {
            handler.removeCallbacks(dispatchPendingHostResume)
            handler.post(dispatchPendingHostResume)
        }
    }

    private fun refreshTheme(config: Configuration? = null) {
        val tm = themeManager
        tm?.updateContext(this)
        val systemTheme = tm?.getSystemThemeForConfig(config) ?: "light"
        val resolved = tm?.getThemeForConfig(config) ?: "light"
        val resolvedChanged = resolved != lastAppliedTheme
        val systemChanged = systemTheme != lastSystemTheme
        if (!resolvedChanged && !systemChanged) {
            return
        }
        if (resolvedChanged) {
            lastAppliedTheme = resolved
            ThemeRefresher.refresh(this, tm, rootLayout, splash, webViewHost)
        }
        lastSystemTheme = systemTheme
        webViewHost?.getWebView()?.evaluateJavascript(
            "window.__AG_SYSTEM_THEME__=" + JSONObject.quote(systemTheme) + ";" +
                "window.__AG_RESOLVED_THEME__=" + JSONObject.quote(resolved) + ";" +
                "window.__agOnSystemThemeChanged && window.__agOnSystemThemeChanged(" +
                JSONObject.quote(systemTheme) + ");",
            null
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val wv = webViewHost?.getWebView()
        BackNavigator.handle(this, wv) { super@MainActivity.onBackPressed() }
    }

    private fun requestAppPermissions() {
        requestStoragePermissions()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val needed = ArrayList<String>()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(PERMISSION_POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(PERMISSION_POST_NOTIFICATIONS)
                notificationPermissionPrompted = true
            }
            if (needed.isNotEmpty()) {
                requestPermissions(needed.toTypedArray(), REQUEST_APP_PERMISSIONS)
            }
        }
    }

    private fun maybeRequestPostNotifications() {
        if (notificationPermissionPrompted || Build.VERSION.SDK_INT < 33) {
            return
        }
        if (checkSelfPermission(PERMISSION_POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionPrompted = true
            requestPermissions(arrayOf(PERMISSION_POST_NOTIFICATIONS), REQUEST_APP_PERMISSIONS)
        }
    }

    private fun requestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                if (!Environment.isExternalStorageManager()) {
                    val prefs = getSharedPreferences("agy_prefs", MODE_PRIVATE)
                    if (prefs.getBoolean("storage_prompted", false)) {
                        return
                    }
                    prefs.edit().putBoolean("storage_prompted", true).apply()
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Exception) {
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ),
                    REQUEST_STORAGE
                )
            }
        }
    }

    override fun onShowFileChooser(
        webView: WebView?,
        callback: ValueCallback<Array<Uri>>?,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ): Boolean {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        filePathCallback = callback

        var chooserIntent: Intent? = null

        // 1. Try standard intent built by Chromium WebChromeClient
        if (fileChooserParams != null) {
            try {
                val defaultIntent = fileChooserParams.createIntent()
                if (defaultIntent != null) {
                    chooserIntent = Intent.createChooser(defaultIntent, "Select Media / Files")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "fileChooserParams.createIntent failed: ${t.message}")
            }
        }

        // 2. Fallback to universal ACTION_GET_CONTENT chooser (supports Gallery, Photos, Files)
        if (chooserIntent == null) {
            val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            if (fileChooserParams != null) {
                val acceptTypes = fileChooserParams.acceptTypes
                if (acceptTypes != null && acceptTypes.isNotEmpty()) {
                    val validMimes = ArrayList<String>()
                    for (type in acceptTypes) {
                        if (type != null && type.contains("/")) {
                            validMimes.add(type.trim())
                        }
                    }
                    if (validMimes.isNotEmpty()) {
                        contentIntent.putExtra(Intent.EXTRA_MIME_TYPES, validMimes.toTypedArray())
                    }
                }
                if (fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                    contentIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
            chooserIntent = Intent.createChooser(contentIntent, "Select Media / Files")
        }

        return try {
            startActivityForResult(chooserIntent, REQUEST_FILE_CHOOSER)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Chooser failed, fallback to plain GET_CONTENT: ${e.message}")
            try {
                val fallback = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    if (fileChooserParams != null &&
                        fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                    ) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                }
                startActivityForResult(fallback, REQUEST_FILE_CHOOSER)
                true
            } catch (ex: Throwable) {
                Log.e(TAG, "Cannot launch file chooser: ${ex.message}")
                filePathCallback?.onReceiveValue(null)
                filePathCallback = null
                false
            }
        }
    }

    fun launchDirectoryPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            startActivityForResult(intent, REQUEST_DIR_CHOOSER)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot launch directory picker: ${t.message}")
            webViewHost?.getWebView()?.evaluateJavascript(
                "window.__onDirectoryPicked && window.__onDirectoryPicked(null);",
                null
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_DIR_CHOOSER) {
            var realPath: String? = null
            if (resultCode == RESULT_OK && data?.data != null) {
                val treeUri = data.data!!
                try {
                    grantUriPermission(packageName, treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) {
                }
                try {
                    contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) {
                }
                realPath = DocumentsContractHelper.resolveTreeUriToPath(this, treeUri)
            }
            val wv = webViewHost?.getWebView()
            if (wv != null) {
                val path = realPath
                wv.post {
                    val jsArg = if (path != null) JSONObject.quote(path) else "null"
                    wv.evaluateJavascript("window.__onDirectoryPicked && window.__onDirectoryPicked($jsArg);", null)
                }
            }
            return
        }
        if (requestCode == REQUEST_FILE_CHOOSER) {
            val cb = filePathCallback ?: return
            var results: Array<Uri>? = null
            try {
                results = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            } catch (t: Throwable) {
                Log.w(TAG, "parseResult error: ${t.message}")
            }
            if (results == null && resultCode == RESULT_OK && data != null) {
                val clipData = data.clipData
                if (clipData != null && clipData.itemCount > 0) {
                    results = Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                } else if (data.data != null) {
                    results = arrayOf(data.data!!)
                } else if (data.dataString != null) {
                    results = arrayOf(Uri.parse(data.dataString))
                }
            }
            if (results != null) {
                for (uri in results) {
                    try {
                        grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Throwable) {
                    }
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Throwable) {
                    }
                }
            }
            cb.onReceiveValue(results)
            filePathCallback = null
        }
    }

    fun requestMediaPermissions(request: PermissionRequest?, permissions: List<String>?) {
        if (pendingPermissionRequest != null && pendingPermissionRequest !== request) {
            try {
                pendingPermissionRequest?.deny()
            } catch (_: Throwable) {
            }
        }
        pendingPermissionRequest = request
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !permissions.isNullOrEmpty()) {
            requestPermissions(permissions.toTypedArray(), REQUEST_MEDIA_PERMISSIONS)
        } else {
            if (request != null) {
                try {
                    request.grant(request.resources)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed granting media permissions: ${t.message}")
                }
            }
            pendingPermissionRequest = null
        }
    }

    fun onMediaPermissionCanceled(request: PermissionRequest?) {
        if (pendingPermissionRequest != null && pendingPermissionRequest === request) {
            pendingPermissionRequest = null
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MEDIA_PERMISSIONS) {
            val req = pendingPermissionRequest
            if (req != null) {
                var allGranted = grantResults.isNotEmpty()
                if (allGranted) {
                    for (res in grantResults) {
                        if (res != PackageManager.PERMISSION_GRANTED) {
                            allGranted = false
                            break
                        }
                    }
                }
                if (allGranted) {
                    try {
                        req.grant(req.resources)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed granting media permissions: ${t.message}")
                    }
                } else {
                    try {
                        req.deny()
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed denying media permissions: ${t.message}")
                    }
                }
                pendingPermissionRequest = null
            }
            return
        }
        if (requestCode == FileDownloader.REQUEST_STORAGE_DOWNLOAD) {
            val wv = webViewHost?.getWebView()
            FileDownloader.onPermissionResult(this, wv, requestCode, grantResults)
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val REQUEST_STORAGE = 100
        private const val REQUEST_FILE_CHOOSER = 1002
        private const val REQUEST_MEDIA_PERMISSIONS = 1003
        private const val REQUEST_APP_PERMISSIONS = 1004
        const val REQUEST_DIR_CHOOSER = 2002
        private const val PERMISSION_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        private const val SPLASH_TIMEOUT_MS = 60000L
        private const val POLL_STARTUP_INTERVAL_MS = 50L
        private const val NETWORK_NOTIFY_DEBOUNCE_MS = 800L
        private const val HOST_RESUME_FALLBACK_DELAY_MS = 180L

        @JvmField
        @Volatile
        var activeActivity: MainActivity? = null

        @Volatile
        private var sInForeground = false

        @JvmStatic
        fun isInForeground(): Boolean = sInForeground

        private fun destroyWebViewInstance(wv: WebView?) {
            if (wv == null) {
                return
            }
            try {
                wv.stopLoading()
                wv.webChromeClient = null
                wv.webViewClient = WebViewClient()
                wv.setDownloadListener(null)
                wv.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "error destroying webView", e)
            }
        }
    }
}
