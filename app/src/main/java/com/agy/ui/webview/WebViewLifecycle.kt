package com.agy.ui.webview

import android.util.Log
import android.webkit.WebView

/** WebView resume/timer/memory lifecycle, kept out of the activity. */
object WebViewLifecycle {

    private const val TAG = "WebViewHost"

    /** Resume the WebView rendering/timers when the host activity returns to the foreground. */
    @JvmStatic
    fun resume(webView: WebView?) {
        if (webView == null) {
            return
        }
        try {
            webView.onResume()
            webView.resumeTimers()
            // Force a compositor repaint when returning from background so devices
            // whose GPU driver drops the WebView surface do not stay stuck on a
            // blank dark background.
            webView.invalidate()
        } catch (e: Exception) {
            Log.w(TAG, "failed to resume webView", e)
        }
    }

    /**
     * Dispatches a single host-resume event to the web layer once the window is
     * visible/focused again. The web bridge (fetch-rewrite.js) coordinates any
     * stream reset and synthetic focus/online/visibility notifications.
     */
    @JvmStatic
    fun notifyHostResume(webView: WebView?, backgroundMs: Long, wasStopped: Boolean) {
        if (webView == null) {
            return
        }
        val elapsed = maxOf(0L, backgroundMs)
        try {
            webView.evaluateJavascript(
                "(function(){ try { " +
                    "window.dispatchEvent(new CustomEvent('agy:host-resume', { detail: { " +
                    "backgroundMs: $elapsed, " +
                    "wasStopped: ${if (wasStopped) "true" else "false"} " +
                    "} })); " +
                    "} catch(e){} })();",
                null
            )
        } catch (e: Exception) {
            Log.w(TAG, "failed to dispatch host-resume to webView", e)
        }
    }

    /**
     * Intentionally a no-op while CoreServerService keeps the backend running:
     * calling webView.onPause() or pauseTimers() suspends/throttles Chromium's
     * WebContents and stalls active ConnectRPC/gRPC-web streaming readers
     * (StreamAgentStateUpdates), leaving the UI stuck on pre-background state.
     */
    @JvmStatic
    fun pause(webView: WebView?) {
        // Intentionally left unpaused so background agent streams keep draining.
    }

    @JvmStatic
    fun freeMemory(webView: WebView?) {
        if (webView == null) {
            return
        }
        try {
            webView.freeMemory()
        } catch (e: Exception) {
            Log.w(TAG, "freeMemory failed", e)
        }
    }
}
