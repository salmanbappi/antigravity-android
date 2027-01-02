package com.agy.bridge

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.agy.core.McpHealthMonitor
import com.agy.core.WakeLockHolder
import com.agy.fs.ProjectFolderDeleter
import com.agy.gateway.handlers.NotificationHandler
import com.agy.oauth.GitHubDeviceAuth
import com.agy.runtime.RuntimeManager
import com.agy.shell.RootBridge
import com.agy.shell.ShizukuBridge
import com.agy.theme.ThemeManager
import com.agy.ui.MainActivity
import com.agy.ui.download.FileDownloader
import com.agy.ui.webview.AgyWebView
import com.agy.ui.webview.ClipboardImageReader
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.nio.charset.Charset
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Minimal, low-privilege JavaScript bridge for the app UI. It is visible to
 * embedded frames, so shell, notification, and arbitrary URL capabilities must
 * not be exposed here. Native-only getters below are intentionally unannotated.
 */
class AndroidBridge @JvmOverloads constructor(
    context: Context,
    runtime: RuntimeManager,
    shizuku: ShizukuBridge,
    root: RootBridge,
    theme: ThemeManager
) {
    constructor(
        context: Context,
        runtime: RuntimeManager,
        shizuku: ShizukuBridge,
        theme: ThemeManager
    ) : this(context, runtime, shizuku, RootBridge.getShared(context), theme)

    private val appContext: Context = context.applicationContext
    private val ui = UiBridge()
    private val themeBridge = ThemeBridge(theme)
    private val engine = EngineBridge(runtime)
    private val config = EngineConfigJson(appContext, runtime, engine, shizuku, root, themeBridge)
    private val bridgeToken = createBlobBridgeToken()
    private val githubAuthExecutor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "AgyGitHubDeviceAuth").apply { isDaemon = true }
    }
    private val projectDeleteExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AgyProjectFolderDelete").apply { isDaemon = true }
    }

    @Volatile
    private var activityRef: WeakReference<MainActivity>? = null

    /** Host activity, used to dismiss the native splash once the UI has painted. */
    fun setActivity(activity: MainActivity?) {
        activityRef = if (activity != null) WeakReference(activity) else null
        ui.setActivity(activity)
    }

    @JavascriptInterface
    fun onUiReady(token: String?) {
        if (matchesNativeBridgeToken(token)) {
            ui.onUiReady()
        }
    }

    @JavascriptInterface
    fun openDirectoryPicker(token: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        val act = activityRef?.get() ?: MainActivity.activeActivity
        act?.runOnUiThread { act.launchDirectoryPicker() }
    }

    @JavascriptInterface
    fun onUiError(token: String?, errorMessage: String?) {
        if (matchesNativeBridgeToken(token)) {
            ui.onUiError(errorMessage)
        }
    }

    @JavascriptInterface
    fun setTheme(token: String?, mode: String?): Boolean {
        return matchesNativeBridgeToken(token) && themeBridge.setTheme(mode)
    }

    @JavascriptInterface
    fun setThemeByUser(token: String?, mode: String?): Boolean {
        return matchesNativeBridgeToken(token) && themeBridge.setThemeByUser(mode)
    }

    @JavascriptInterface
    fun onVisualThemeChanged(token: String?, visual: String?) {
        if (matchesNativeBridgeToken(token)) {
            themeBridge.onVisualThemeChanged(visual)
        }
    }

    @JavascriptInterface
    fun getTheme(): String = themeBridge.getTheme()

    @JavascriptInterface
    fun getSystemTheme(): String = themeBridge.getSystemTheme()

    @JavascriptInterface
    fun isDesktopMode(): Boolean = ui.isDesktopMode()

    @JavascriptInterface
    fun setDesktopMode(token: String?, enabled: Boolean) {
        if (matchesNativeBridgeToken(token)) {
            ui.setDesktopMode(enabled)
        }
    }

    @JavascriptInterface
    fun getTextZoom(): Int = ui.getTextZoom()

    @JavascriptInterface
    fun setTextZoom(token: String?, zoom: Int) {
        if (matchesNativeBridgeToken(token)) {
            ui.setTextZoom(zoom)
        }
    }

    /** Restarts CoreServerService and reloads the WebView once the engine is ready again. */
    @JavascriptInterface
    fun relaunchApp(token: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        val act = activityRef?.get() ?: MainActivity.activeActivity
        act?.runOnUiThread { act.relaunchCore() }
    }

    // Native-only helpers used while preparing the trusted app document.
    fun isEngineReady(): Boolean = engine.isReady()

    fun getEnginePort(): Int = engine.getPort()

    fun getEngineBaseUrl(): String = engine.getBaseUrl()

    fun getCsrfToken(): String? = engine.getCsrfToken()

    fun getConfig(): String = config.get()

    /** Native-only token inserted into the trusted top-level document. */
    fun getBlobBridgeToken(): String = bridgeToken

    /**
     * Posts a native Android notification when the agent completes a task or requires
     * action while the host activity is backgrounded. Guarded by the top-level document token.
     */
    @JavascriptInterface
    fun notifyAgentEvent(token: String?, eventType: String?, title: String?, body: String?) {
        notifyAgentEventRich(token, eventType, title, body, null, null, false)
    }

    /**
     * Posts a native Android notification with conversation deep-link metadata when
     * the agent completes a task, replies, or needs input while backgrounded.
     */
    @JavascriptInterface
    fun notifyAgentEventRich(
        token: String?,
        eventType: String?,
        title: String?,
        body: String?,
        conversationId: String?,
        notificationId: String?,
        silent: Boolean
    ) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        if (MainActivity.isInForeground()) {
            return
        }
        val tag = if (eventType != null && eventType.trim().isNotEmpty()) {
            "agy_agent_" + eventType.trim()
        } else {
            "agy_agent_done"
        }
        NotificationHandler.postAgentAlert(
            appContext, tag, title, body, conversationId, silent
        )
    }

    /** Returns true iff MainActivity is currently resumed in the foreground. */
    @JavascriptInterface
    fun isInForeground(): Boolean = MainActivity.isInForeground()

    /** Renews the CoreServerService partial wake lock lease for an active JS/agent operation. */
    @JavascriptInterface
    fun acquireWakeLease(token: String?, durationMs: Long) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        WakeLockHolder.getShared().renewLease(appContext, durationMs)
    }

    /** Atomically claims an exclusive MCP refresh slot shared with native McpHealthMonitor. */
    @JavascriptInterface
    fun tryClaimMcpRefresh(token: String?, serverName: String?): Boolean {
        if (!matchesNativeBridgeToken(token)) {
            return false
        }
        return McpHealthMonitor.tryClaimRefresh(serverName)
    }

    /** Releases a previously claimed MCP refresh slot while preserving backoff until READY. */
    @JavascriptInterface
    fun releaseMcpRefresh(token: String?, serverName: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        McpHealthMonitor.releaseRefresh(serverName)
    }

    /** Clears shared MCP retry backoff once a server reports READY. */
    @JavascriptInterface
    fun markMcpServerReady(token: String?, serverName: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        McpHealthMonitor.markServerReady(serverName)
    }

    /** Clears shared MCP retry backoff deadlines (e.g. on network recovery) while keeping active claims. */
    @JavascriptInterface
    fun resetMcpBackoff(token: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        McpHealthMonitor.resetAllBackoff()
    }

    /** Marks whether an agent turn is actively running from the Web UI (bounded by service lifetime). */
    @JavascriptInterface
    fun setAgentTurnActive(token: String?, active: Boolean) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        val holder = WakeLockHolder.getShared()
        holder.setTagHeld(appContext, "js_agent_turn", active)
        if (active) {
            holder.renewLease(appContext, WakeLockHolder.ACTIVITY_LEASE_MS)
        }
    }

    /** Opens Android's per-app notification settings screen. */
    @JavascriptInterface
    fun openNotificationSettings(token: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        NotificationHandler.openNotificationSettings(appContext)
    }

    /**
     * Checks clipboard image MIME metadata without reading clip content, avoiding
     * Android 12+ clipboard toast notifications unless an image is actually present.
     */
    @JavascriptInterface
    fun hasClipboardImage(token: String?): Boolean {
        if (!matchesNativeBridgeToken(token)) {
            return false
        }
        return ClipboardImageReader.hasClipboardImage(appContext)
    }

    /**
     * Reads, downscales, and delivers a clipboard image asynchronously on a background
     * thread to avoid blocking the WebView JS thread.
     */
    @JavascriptInterface
    fun requestClipboardImagePaste(token: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        val act = activityRef?.get() ?: MainActivity.activeActivity
        val wv = act?.getWebView() ?: return
        Thread({
            val img = ClipboardImageReader.readFromClipboard(appContext)
            AgyWebView.dispatchImageToWebView(wv, img)
        }, "AgyClipImagePaste").apply {
            isDaemon = true
            start()
        }
    }

    /** Reads an image URI from Android's clipboard for scripts holding the top-level token. */
    @JavascriptInterface
    fun readClipboardImage(token: String?): String {
        if (!matchesNativeBridgeToken(token)) {
            return ""
        }
        val img = ClipboardImageReader.readFromClipboard(appContext)
        return img?.toJson()?.toString() ?: ""
    }

    /** Saves a downloaded blob only for scripts holding the top-level document token. */
    @JavascriptInterface
    fun saveBlob(token: String?, base64Data: String?, filename: String?, mimeType: String?) {
        if (!matchesNativeBridgeToken(token)) {
            return
        }
        val act = activityRef?.get() ?: MainActivity.activeActivity
        if (act != null) {
            FileDownloader.handleBlobData(act, base64Data, filename, mimeType)
        }
    }

    /**
     * Starts GitHub OAuth Device Flow asynchronously (POST https://github.com/login/device/code)
     * and delivers the JSON response to `window.__agGitHubDeviceAuthCallback(reqId, json)`.
     */
    @JavascriptInterface
    fun startGitHubDeviceAuth(token: String?, reqId: String?, scope: String?) {
        if (!matchesNativeBridgeToken(token) || reqId == null || reqId.trim().isEmpty()) {
            return
        }
        githubAuthExecutor.execute {
            val res = GitHubDeviceAuth.startDeviceFlow(scope)
            dispatchGitHubDeviceAuthCallback(reqId, res)
        }
    }

    /**
     * Polls GitHub OAuth Device Flow asynchronously (POST https://github.com/login/oauth/access_token)
     * and delivers the JSON response to `window.__agGitHubDeviceAuthCallback(reqId, json)`.
     */
    @JavascriptInterface
    fun pollGitHubDeviceAuth(token: String?, reqId: String?, deviceCode: String?) {
        if (!matchesNativeBridgeToken(token) || reqId == null || reqId.trim().isEmpty()) {
            return
        }
        githubAuthExecutor.execute {
            val res = GitHubDeviceAuth.pollDeviceFlow(deviceCode)
            dispatchGitHubDeviceAuthCallback(reqId, res)
        }
    }

    /** Opens GitHub's device verification page (strictly restricted to github.com/login/device). */
    @JavascriptInterface
    fun openGitHubDevicePage(token: String?, verificationUri: String?): Boolean {
        if (!matchesNativeBridgeToken(token)) {
            return false
        }
        return GitHubDeviceAuth.openVerificationUrl(appContext, verificationUri)
    }

    /** Copies the GitHub device user code to Android's clipboard on the UI thread. */
    @JavascriptInterface
    fun copyGitHubDeviceCode(token: String?, userCode: String?): Boolean {
        if (!matchesNativeBridgeToken(token)) {
            return false
        }
        return GitHubDeviceAuth.copyUserCode(appContext, userCode)
    }

    private fun dispatchGitHubDeviceAuthCallback(reqId: String?, result: JSONObject?) {
        val act = activityRef?.get() ?: MainActivity.activeActivity
        val wv: WebView? = act?.getWebView()
        if (wv == null || reqId == null || result == null) {
            return
        }
        val payloadStr = result.toString()
        wv.post {
            try {
                val js = "window.__agGitHubDeviceAuthCallback && window.__agGitHubDeviceAuthCallback(" +
                    JSONObject.quote(reqId) + "," +
                    JSONObject.quote(payloadStr) + ");"
                wv.evaluateJavascript(js, null)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Safely deletes a local project directory on a background executor after strict
     * token and path-safety validation. Returns JSON `{ok, path, error}`.
     */
    @JavascriptInterface
    fun deleteProjectFolder(token: String?, rawPath: String?): String {
        if (!matchesNativeBridgeToken(token)) {
            return ProjectFolderDeleter.buildJson(false, "", "Unauthorized bridge call")
        }
        val validation = ProjectFolderDeleter.validateTarget(appContext, rawPath)
        if (!validation.ok) {
            return ProjectFolderDeleter.buildJson(false, validation.canonicalPath, validation.error)
        }
        projectDeleteExecutor.execute {
            ProjectFolderDeleter.deleteValidatedDirectory(
                validation.canonicalDir, validation.canonicalPath
            )
        }
        return ProjectFolderDeleter.buildJson(true, validation.canonicalPath, "")
    }

    private fun matchesNativeBridgeToken(candidate: String?): Boolean {
        if (candidate == null) {
            return false
        }
        return try {
            val expected = bridgeToken.toByteArray(Charset.forName("UTF-8"))
            val actual = candidate.toByteArray(Charset.forName("UTF-8"))
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private fun createBlobBridgeToken(): String {
            val random = ByteArray(32)
            SecureRandom().nextBytes(random)
            val hex = "0123456789abcdef".toCharArray()
            val encoded = CharArray(random.size * 2)
            for (i in random.indices) {
                val value = random[i].toInt() and 0xff
                encoded[i * 2] = hex[value ushr 4]
                encoded[i * 2 + 1] = hex[value and 0x0f]
            }
            return String(encoded)
        }
    }
}
