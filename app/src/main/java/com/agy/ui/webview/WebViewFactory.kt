package com.agy.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import com.agy.BuildConfig
import com.agy.bridge.AndroidBridge
import com.agy.theme.ThemeManager

/** Creates and hardware-configures the host WebView. */
object WebViewFactory {

    private const val TAG = "WebViewHost"

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility", "JavascriptInterface")
    fun create(context: Context, bridge: AndroidBridge, theme: ThemeManager): WebView {
        val view: WebView = AgyWebView(context).apply {
            setBackgroundColor(theme.getBackgroundColor())
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus(View.FOCUS_DOWN)
            // Do NOT set LAYER_TYPE_HARDWARE on WebView: Chromium internally handles
            // its own hardware-accelerated compositor. Setting an Android View hardware
            // layer forces Android RenderNode to allocate an extra full-screen FBO texture
            // and perform an unnecessary extra blit at 120Hz, causing severe GPU stalls.
            setLayerType(View.LAYER_TYPE_NONE, null)
            // Delegate overscroll to web CSS (contain) and eliminate double scrollbar draws on UI thread
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            addJavascriptInterface(bridge, "Android")
            // Android WebView needs an explicit focus grant for the soft keyboard to show,
            // but skip redundant focus traversal when the WebView already owns focus.
            setOnTouchListener { v, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && !v.hasFocus()) {
                    (v as WebView).requestFocus(View.FOCUS_DOWN)
                }
                false
            }
        }

        WebSettingsFactory.configure(view)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                // Keep the WebView renderer at IMPORTANT priority even when the
                // activity is backgrounded, matching CoreServerService's foreground
                // lifetime so Android/OEMs do not freeze or kill active streams.
                view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } catch (t: Throwable) {
                Log.w(TAG, "setRendererPriorityPolicy failed", t)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        return view
    }
}
