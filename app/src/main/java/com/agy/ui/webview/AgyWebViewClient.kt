package com.agy.ui.webview

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.agy.bridge.AndroidBridge
import com.agy.core.CoreReadyProbe
import com.agy.oauth.OAuthManager
import com.agy.util.SensitiveDataRedactor
import com.agy.util.TrustedCoreOrigin

/** WebView client: OAuth interception, loopback TLS, and static asset serving. */
class AgyWebViewClient(
    private val context: Context,
    private val oauth: OAuthManager,
    private val assetServer: LocalAssetServer,
    private val bridge: AndroidBridge,
    private val listener: WebViewHost.Listener?
) : WebViewClient() {

    override fun onReceivedError(v: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
        if (req?.url != null) {
            val desc = err?.description?.toString() ?: "unknown"
            Log.w(TAG, "Resource load error: ${SensitiveDataRedactor.safeUrl(req.url.toString())} err=$desc")
            if (req.isForMainFrame && listener != null) {
                listener.onMainFrameError("Failed to load UI: $desc")
            }
        }
    }

    override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return true
        Log.i(TAG, "shouldOverrideUrlLoading url=${SensitiveDataRedactor.safeUrl(uri.toString())}")
        if (!request.isForMainFrame) {
            // The web UI intentionally embeds HTTPS previews. Keep those working,
            // while refusing file/javascript/intent and other non-web subframes.
            val scheme = uri.scheme
            return !"https".equals(scheme, ignoreCase = true) &&
                !"about".equals(scheme, ignoreCase = true)
        }
        return handleNavigation(v, uri.toString())
    }

    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean {
        Log.i(TAG, "shouldOverrideUrlLoading(deprecated) url=${SensitiveDataRedactor.safeUrl(url)}")
        return handleNavigation(v, url)
    }

    private fun handleNavigation(v: WebView?, url: String?): Boolean {
        if (url.isNullOrEmpty() || url == "about:blank") {
            return false
        }
        try {
            val uri = Uri.parse(url)
            if (!TrustedCoreOrigin.matches(uri, bridge.getEnginePort())) {
                val scheme = uri.scheme
                if ("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) {
                    // Do not open internal backend API endpoints in external browser
                    if (url.contains("googleapis.com/oauth2/v2/userinfo") ||
                        url.contains("googleapis.com/auth")
                    ) {
                        return true
                    }
                    Log.i(TAG, "non-core navigation -> external browser: ${SensitiveDataRedactor.safeUrl(url)}")
                    oauth.openInBrowser(context, url)
                }
                // Never fall through to render a non-core top-level document in
                // the WebView if no browser handler is installed.
                return true
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot parse uri: ${SensitiveDataRedactor.safeUrl(url)}", e)
            return true
        }
        return oauth.intercept(context, url)
    }

    /**
     * Server-side (3xx) redirects do not always reach shouldOverrideUrlLoading;
     * only the exact core origin may remain in the bridge-enabled WebView.
     */
    override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
        if (url.isNullOrEmpty() || url == "about:blank") {
            return
        }
        try {
            val uri = Uri.parse(url)
            if (!TrustedCoreOrigin.matches(uri, bridge.getEnginePort())) {
                Log.i(TAG, "onPageStarted intercepted non-core url: ${SensitiveDataRedactor.safeUrl(url)}")
                v?.stopLoading()
                val scheme = uri.scheme
                if ("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) {
                    if (!url.contains("googleapis.com/oauth2/v2/userinfo") &&
                        !url.contains("googleapis.com/auth")
                    ) {
                        oauth.openInBrowser(context, url)
                    }
                }
                return
            }
        } catch (_: Exception) {
            v?.stopLoading()
            return
        }
        if (oauth.intercept(context, url)) {
            Log.i(TAG, "onPageStarted stopped auth url=${SensitiveDataRedactor.safeUrl(url)}")
            v?.stopLoading()
        }
    }

    override fun onReceivedSslError(v: WebView?, handler: SslErrorHandler?, error: SslError?) {
        val rawUrl = error?.url
        var isCoreTls = false
        if (rawUrl != null) {
            try {
                val uri = Uri.parse(rawUrl)
                val scheme = uri.scheme
                isCoreTls = TrustedCoreOrigin.matches(uri, bridge.getEnginePort()) ||
                    ("wss".equals(scheme, ignoreCase = true) &&
                        uri.host == "127.0.0.1" &&
                        uri.userInfo == null &&
                        uri.port == bridge.getEnginePort())
                if (isCoreTls && CoreReadyProbe.matchesCert(context, error.certificate)) {
                    handler?.proceed()
                    return
                }
            } catch (_: Exception) {
            }
        }
        Log.w(TAG, "rejecting TLS error in WebView: ${SensitiveDataRedactor.safeUrl(rawUrl ?: "")}")
        handler?.cancel()
        if (isCoreTls && listener != null) {
            listener.onMainFrameError("Local TLS certificate verification failed for core server.")
        }
    }

    override fun shouldInterceptRequest(v: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        val uri = request?.url ?: return null
        return assetServer.intercept(context, uri, request.method, bridge.getEnginePort())
    }

    @Deprecated("Deprecated in Java")
    override fun shouldInterceptRequest(v: WebView?, url: String?): WebResourceResponse? {
        if (url == null) {
            return null
        }
        return try {
            assetServer.intercept(context, Uri.parse(url), "GET", bridge.getEnginePort())
        } catch (_: Exception) {
            null
        }
    }

    override fun onPageFinished(v: WebView?, url: String?) {
        listener?.onPageFinished(url)
    }

    @TargetApi(Build.VERSION_CODES.O)
    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        var didCrash = false
        var priority = -1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail != null) {
            didCrash = detail.didCrash()
            priority = detail.rendererPriorityAtExit()
        }
        Log.e(TAG, "WebView renderer process gone (didCrash=$didCrash, priority=$priority); recovering")
        listener?.onRenderProcessGone(didCrash)
        return true
    }

    companion object {
        private const val TAG = "WebViewHost"
    }
}
