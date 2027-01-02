package com.agy.ui.lifecycle

import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.SystemClock
import android.webkit.WebView
import com.agy.ui.webview.WebViewHost
import com.agy.ui.webview.WebViewLifecycle

/** Activity lifecycle glue: WebView resume, trim-memory and handler teardown. */
object AppLifecycle {
    private const val TRIM_COOLDOWN_MS = 5000L
    private var lastTrimMs = 0L

    @JvmStatic
    fun resume(webView: WebView?) {
        WebViewLifecycle.resume(webView)
    }

    @JvmStatic
    fun notifyHostResume(webView: WebView?, backgroundMs: Long, wasStopped: Boolean) {
        WebViewLifecycle.notifyHostResume(webView, backgroundMs, wasStopped)
    }

    @JvmStatic
    fun pause(webView: WebView?) {
        WebViewLifecycle.pause(webView)
    }

    @JvmStatic
    fun trimMemory(level: Int, handler: Handler, host: WebViewHost?) {
        host ?: return
        val shouldFree = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (!shouldFree) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTrimMs < TRIM_COOLDOWN_MS) return
        lastTrimMs = now
        handler.post { host.freeMemory() }
    }

    @JvmStatic
    fun destroy(handler: Handler) {
        handler.removeCallbacksAndMessages(null)
    }
}
