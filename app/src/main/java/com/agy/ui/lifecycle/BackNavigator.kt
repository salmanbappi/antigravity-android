package com.agy.ui.lifecycle

import android.app.Activity
import android.os.Build
import android.webkit.WebView

/**
 * Back handling: let the web UI step back inside open overlays, dismiss
 * non-URL-backed dialogs/sheets, or step back one SPA router entry via
 * `window.history.back()` before falling back to WebView history or
 * finishing the activity.
 */
object BackNavigator {
    private const val JS_HANDLE_BACK =
        "(function(){if(typeof window.__agHandleBack!=='function')return '0';" +
            "var r=window.__agHandleBack();" +
            "return r==='exit'?'2':(r?'1':'0');})()"

    private fun isActivityAlive(activity: Activity?): Boolean {
        if (activity == null) return true
        if (activity.isFinishing) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed) {
            return false
        }
        return true
    }

    @JvmStatic
    fun handle(activity: Activity?, webView: WebView?, fallback: Runnable?) {
        if (!isActivityAlive(activity)) return
        if (webView == null) {
            fallback?.run()
            return
        }
        try {
            webView.evaluateJavascript(JS_HANDLE_BACK) { value ->
                if (value == "\"1\"") return@evaluateJavascript
                if (!isActivityAlive(activity)) return@evaluateJavascript
                if (value == "\"2\"") {
                    fallback?.run()
                    return@evaluateJavascript
                }
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    fallback?.run()
                }
            }
        } catch (_: Throwable) {
            if (!isActivityAlive(activity)) return
            if (webView.canGoBack()) {
                webView.goBack()
            } else {
                fallback?.run()
            }
        }
    }
}
