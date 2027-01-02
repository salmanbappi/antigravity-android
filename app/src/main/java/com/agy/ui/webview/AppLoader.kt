package com.agy.ui.webview

import android.content.Context
import android.util.Log
import android.webkit.WebView
import com.agy.bridge.AndroidBridge
import com.agy.theme.ThemeColors
import com.agy.theme.ThemeManager
import com.agy.util.AssetReader

/**
 * Loads our asset UI (assets/web/index.html) with the app config injected ahead
 * of every app script, based at the core's https origin so relative assets and
 * ConnectRPC are same-origin.
 */
object AppLoader {

    private const val TAG = "WebViewHost"
    private const val APP_ASSET = "web/index.html"

    @JvmStatic
    fun load(context: Context, webView: WebView, theme: ThemeManager?, bridge: AndroidBridge) {
        val html = AssetReader.readString(context, APP_ASSET)
        if (html == null) {
            Log.e(TAG, "cannot read $APP_ASSET; UI not loaded")
            return
        }
        val port = bridge.getEnginePort()
        // Paint the WebView in the persisted theme BEFORE loading so any frame
        // shown under the fading splash matches the in-app background (no
        // white/dark mismatch flash).
        theme?.applyToWebView(webView)
        val hostTheme = when {
            theme != null && theme.mode() == ThemeColors.MODE_DARK -> "dark"
            theme != null && theme.mode() == ThemeColors.MODE_LIGHT -> "light"
            else -> "system"
        }
        val origin = "https://127.0.0.1:$port/"
        val historyUrl = "$origin?hostTheme=$hostTheme"
        val isDesktop = DesktopModePrefs.isDesktopMode(context)
        webView.loadDataWithBaseURL(
            origin,
            AppHtmlInjector.inject(html, bridge, theme, isDesktop),
            "text/html",
            "UTF-8",
            historyUrl
        )
    }
}
