package com.agy.ui.webview

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Message
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.agy.BuildConfig
import com.agy.ui.MainActivity
import com.agy.util.SensitiveDataRedactor

/** Routes console output to logcat, popups to PopupWindowHandler, and file chooser to callback. */
class AgyWebChromeClient @JvmOverloads constructor(
    private val popupHandler: PopupWindowHandler,
    private val fileChooserCallback: FileChooserCallback? = null
) : WebChromeClient() {

    interface FileChooserCallback {
        fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean
    }

    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
        if (cm != null) {
            val lvl = cm.messageLevel()
            if (!BuildConfig.DEBUG &&
                lvl != ConsoleMessage.MessageLevel.ERROR &&
                lvl != ConsoleMessage.MessageLevel.WARNING
            ) {
                return true
            }
            val msg = SensitiveDataRedactor.redactLine(cm.message())
            val src = SensitiveDataRedactor.safeUrl(cm.sourceId())
            val line = cm.lineNumber()
            val tag = "AGY_JS"
            when (lvl) {
                ConsoleMessage.MessageLevel.ERROR -> Log.e(tag, "[$src:$line] $msg")
                ConsoleMessage.MessageLevel.WARNING -> Log.w(tag, "[$src:$line] $msg")
                else -> Log.i(tag, "[$src:$line] $msg")
            }
        }
        return true
    }

    override fun onCreateWindow(
        parent: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        return popupHandler.handle(parent, isDialog, isUserGesture, resultMsg)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        if (fileChooserCallback != null) {
            return fileChooserCallback.onShowFileChooser(webView, filePathCallback, fileChooserParams)
        }
        return super.onShowFileChooser(webView, filePathCallback, fileChooserParams)
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        val activity = MainActivity.activeActivity
        if (activity == null) {
            try {
                request.deny()
            } catch (_: Throwable) {
            }
            return
        }
        activity.runOnUiThread {
            try {
                val neededPermissions = ArrayList<String>()
                for (res in request.resources) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE == res) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                            activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            neededPermissions.add(Manifest.permission.RECORD_AUDIO)
                        }
                    } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE == res) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                            activity.checkSelfPermission(Manifest.permission.CAMERA) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            neededPermissions.add(Manifest.permission.CAMERA)
                        }
                    }
                }
                if (neededPermissions.isEmpty()) {
                    request.grant(request.resources)
                } else {
                    activity.requestMediaPermissions(request, neededPermissions)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "onPermissionRequest error: ${t.message}")
            }
        }
    }

    override fun onPermissionRequestCanceled(request: PermissionRequest?) {
        if (request != null) {
            MainActivity.activeActivity?.onMediaPermissionCanceled(request)
        }
    }

    companion object {
        private const val TAG = "WebViewHost"
    }
}
