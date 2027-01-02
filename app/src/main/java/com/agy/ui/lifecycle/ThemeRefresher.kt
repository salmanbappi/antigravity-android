package com.agy.ui.lifecycle

import android.app.Activity
import android.view.View
import com.agy.theme.ThemeManager
import com.agy.ui.splash.SplashController
import com.agy.ui.webview.WebViewHost

/** Re-applies the resolved theme to the activity, splash and host WebView. */
object ThemeRefresher {
    @JvmStatic
    fun refresh(
        activity: Activity,
        theme: ThemeManager?,
        rootLayout: View?,
        splash: SplashController?,
        host: WebViewHost?,
    ) {
        if (theme != null) {
            theme.updateContext(activity)
            theme.applyToActivity(activity)
        }
        rootLayout?.setBackgroundColor(theme?.getBackgroundColor() ?: 0xFF101010.toInt())
        splash?.refresh()
        if (host != null && theme != null) {
            theme.applyToWebView(host.getWebView())
        }
    }
}
