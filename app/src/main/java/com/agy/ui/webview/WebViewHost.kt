package com.agy.ui.webview

import android.content.Context
import android.webkit.WebView
import com.agy.bridge.AndroidBridge
import com.agy.oauth.OAuthManager
import com.agy.theme.ThemeManager
import com.agy.ui.MainActivity
import com.agy.ui.download.FileDownloader
import com.agy.util.CoreUrl

/**
 * Builds and configures the single WebView that hosts *our* patched UI
 * (assets/web/index.html). The HTML is injected inline but based at the core's
 * https origin. The native object is exposed as `Android`.
 */
class WebViewHost @JvmOverloads constructor(
    private val context: Context,
    private val theme: ThemeManager,
    private val oauth: OAuthManager,
    private val bridge: AndroidBridge,
    fileChooserCallback: AgyWebChromeClient.FileChooserCallback? = null
) {
    interface Listener {
        fun onPageFinished(url: String?)

        fun onRenderProcessGone(didCrash: Boolean) {}

        fun onMainFrameError(message: String?) {}
    }

    private val hostWebView: WebView = WebViewFactory.create(context, bridge, theme)
    private var listener: Listener? = null

    init {
        hostWebView.webChromeClient = AgyWebChromeClient(
            PopupWindowHandler(context, oauth),
            fileChooserCallback
        )
        hostWebView.webViewClient = AgyWebViewClient(
            context,
            oauth,
            LocalAssetServer(context),
            bridge,
            object : Listener {
                override fun onPageFinished(url: String?) {
                    listener?.onPageFinished(url)
                }

                override fun onRenderProcessGone(didCrash: Boolean) {
                    listener?.onRenderProcessGone(didCrash)
                }

                override fun onMainFrameError(message: String?) {
                    listener?.onMainFrameError(message)
                }
            }
        )
        hostWebView.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            val act = MainActivity.activeActivity
            if (act != null) {
                FileDownloader.handleDownload(
                    act, hostWebView, url, userAgent, contentDisposition, mimetype, contentLength
                )
            }
        }
    }

    fun getWebView(): WebView = hostWebView

    /** Releases WebView renderer caches; safe to call repeatedly. */
    fun freeMemory() {
        WebViewLifecycle.freeMemory(hostWebView)
    }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun isDesktopMode(): Boolean = DesktopModePrefs.isDesktopMode(context)

    fun setDesktopMode(enabled: Boolean) {
        DesktopModePrefs.setDesktopMode(context, enabled)
        hostWebView.post {
            WebSettingsFactory.applyDesktopMode(hostWebView, enabled)
            hostWebView.reload()
        }
    }

    fun getTextZoom(): Int = TextZoomPrefs.getTextZoom(context)

    fun setTextZoom(zoom: Int) {
        val clamped = TextZoomPrefs.clamp(zoom)
        TextZoomPrefs.setTextZoom(context, clamped)
        hostWebView.post { WebSettingsFactory.applyTextZoom(hostWebView, clamped) }
    }

    /** Loads our asset UI with the app config injected ahead of every app script. */
    fun loadApp() {
        AppLoader.load(context, hostWebView, theme, bridge)
    }

    companion object {
        const val DESKTOP_UA = WebSettingsFactory.DESKTOP_UA

        @JvmStatic
        fun startUrl(port: Int): String = CoreUrl.startUrl(port)

        @JvmStatic
        fun startUrl(port: Int, csrfToken: String?): String = CoreUrl.startUrl(port, csrfToken)
    }
}
