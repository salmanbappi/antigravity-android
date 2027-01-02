package com.agy.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Message
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.agy.oauth.OAuthManager
import com.agy.util.SensitiveDataRedactor

/**
 * Handles `window.open`: the popup is a fresh WebView whose navigations
 * are intercepted for OAuth (Google blocks WebView login).
 */
class PopupWindowHandler(
    private val context: Context,
    private val oauth: OAuthManager
) {
    @SuppressLint("SetJavaScriptEnabled")
    fun handle(parent: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
        Log.i(TAG, "onCreateWindow isDialog=$isDialog isUserGesture=$isUserGesture")
        val popup = WebView(context)
        popup.settings.javaScriptEnabled = true
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString()
                Log.i(TAG, "popup shouldOverrideUrlLoading url=${SensitiveDataRedactor.safeUrl(url)}")
                if (!url.isNullOrEmpty() && url != "about:blank") {
                    oauth.openInBrowser(context, url)
                    try {
                        popup.destroy()
                    } catch (_: Exception) {
                    }
                    return true
                }
                return false
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean {
                Log.i(TAG, "popup shouldOverrideUrlLoading(deprecated) url=${SensitiveDataRedactor.safeUrl(url)}")
                if (!url.isNullOrEmpty() && url != "about:blank") {
                    oauth.openInBrowser(context, url)
                    try {
                        popup.destroy()
                    } catch (_: Exception) {
                    }
                    return true
                }
                return false
            }

            override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrEmpty() && url != "about:blank") {
                    Log.i(TAG, "popup onPageStarted opened in browser url=${SensitiveDataRedactor.safeUrl(url)}")
                    v?.stopLoading()
                    oauth.openInBrowser(context, url)
                    try {
                        popup.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        val transport = resultMsg?.obj as? WebView.WebViewTransport
        if (transport != null) {
            transport.webView = popup
            resultMsg.sendToTarget()
        }
        return true
    }

    companion object {
        private const val TAG = "WebViewHost"
    }
}
