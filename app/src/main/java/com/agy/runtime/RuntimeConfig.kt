package com.agy.runtime

import android.content.Context
import com.agy.BuildConfig

/** App-level constants sourced from the generated BuildConfig. */
object RuntimeConfig {
    const val DEFAULT_HTTPS_PORT: Int = BuildConfig.PORT
    const val CORE_VERSION: String = BuildConfig.CORE_VERSION
    const val APP_VERSION_NAME: String = BuildConfig.APP_VERSION_NAME
    const val APP_VERSION_CODE: Int = BuildConfig.APP_VERSION_CODE
    const val MIN_API: Int = BuildConfig.MIN_API
    const val TARGET_SDK: Int = BuildConfig.TARGET_SDK
    @JvmField val DEBUG: Boolean = BuildConfig.DEBUG

    @JvmStatic
    fun httpsPort(appContext: Context?): Int {
        if (appContext != null) {
            try {
                val resId = appContext.resources.getIdentifier(
                    "https_server_port",
                    "integer",
                    appContext.packageName,
                )
                if (resId != 0) return appContext.resources.getInteger(resId)
            } catch (_: Exception) {
            }
        }
        return DEFAULT_HTTPS_PORT
    }
}
