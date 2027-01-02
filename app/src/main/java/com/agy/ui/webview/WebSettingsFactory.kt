package com.agy.ui.webview

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import com.agy.runtime.RuntimeConfig

/** Applies the full WebView settings profile (desktop UA, file access, TLS). */
object WebSettingsFactory {

    private const val TAG = "WebViewHost"

    const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/130.0.0.0 Safari/537.36 Antigravity/${RuntimeConfig.CORE_VERSION}"

    private var defaultUserAgent: String? = null

    @JvmStatic
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(view: WebView) {
        val settings = view.settings
        if (defaultUserAgent == null) {
            defaultUserAgent = settings.userAgentString
        }
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.mediaPlaybackRequiresUserGesture = false

        val desktop = DesktopModePrefs.isDesktopMode(view.context)
        applyDesktopMode(view, desktop)

        val textZoom = TextZoomPrefs.getTextZoom(view.context)
        applyTextZoom(view, textZoom)

        // The app document uses its pinned HTTPS loopback origin; file:// access
        // and HTTP mixed content are not needed and expand the bridge attack surface.
        settings.allowFileAccess = false
        settings.allowContentAccess = true // Needed for content:// file-picker results.
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false
        // Allow loopback HTTP sidecars (e.g. Swarm on 127.0.0.1:port) embedded in the HTTPS core app
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.safeBrowsingEnabled = true
        }
        // Disable offscreen pre-raster on mobile: On high-resolution (1080x2400) 120Hz displays,
        // pre-rasterizing off-screen tiles saturates the mobile GPU command buffer and starves
        // the visible frame compositor (causing massive frame drops and GPU latency).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                settings.offscreenPreRaster = false
            } catch (e: Exception) {
                Log.w(TAG, "setOffscreenPreRaster failed", e)
            }
        }
    }

    @JvmStatic
    fun applyDesktopMode(view: WebView, desktop: Boolean) {
        val settings = view.settings
        if (defaultUserAgent == null) {
            defaultUserAgent = settings.userAgentString
        }
        settings.userAgentString = if (desktop) DESKTOP_UA else defaultUserAgent
        settings.useWideViewPort = desktop
        settings.loadWithOverviewMode = desktop
    }

    @JvmStatic
    fun applyTextZoom(view: WebView, zoom: Int) {
        view.settings.textZoom = TextZoomPrefs.clamp(zoom)
    }
}
