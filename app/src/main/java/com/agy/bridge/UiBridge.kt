package com.agy.bridge

import android.util.Log
import com.agy.ui.MainActivity
import com.agy.util.SensitiveDataRedactor
import java.lang.ref.WeakReference

/**
 * Routes UI-ready/error callbacks from JS to the host activity. addJavascriptInterface
 * callbacks land on a WebView thread, so hop to the main thread first.
 */
class UiBridge {

    @Volatile
    private var activityRef: WeakReference<MainActivity>? = null

    fun setActivity(activity: MainActivity?) {
        activityRef = if (activity != null) WeakReference(activity) else null
    }

    fun onUiReady() {
        Log.i(TAG, "onUiReady() received from JavaScript; posting dismissSplash")
        val host = activityRef?.get() ?: return
        host.runOnUiThread { host.dismissSplash() }
    }

    fun onUiError(errorMessage: String?) {
        val safeError = SensitiveDataRedactor.redactLine(errorMessage)
        Log.e(TAG, "onUiError() received from JavaScript: $safeError")
        val host = activityRef?.get() ?: return
        host.runOnUiThread { host.showFatalError(safeError) }
    }

    fun isDesktopMode(): Boolean {
        val host = activityRef?.get()
        return host?.isDesktopMode() ?: false
    }

    fun setDesktopMode(enabled: Boolean) {
        val host = activityRef?.get() ?: return
        host.runOnUiThread { host.setDesktopMode(enabled) }
    }

    fun getTextZoom(): Int {
        val host = activityRef?.get()
        return host?.getTextZoom() ?: 100
    }

    fun setTextZoom(zoom: Int) {
        val host = activityRef?.get() ?: return
        host.runOnUiThread { host.setTextZoom(zoom) }
    }

    companion object {
        private const val TAG = "AndroidBridge"
    }
}
