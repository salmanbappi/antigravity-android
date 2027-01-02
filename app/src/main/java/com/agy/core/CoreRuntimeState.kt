package com.agy.core

import com.agy.runtime.RuntimeConfig

/** Cross-component state shared by the service, the bridge and the UI. */
object CoreRuntimeState {
    @Volatile
    private var stateListener: Runnable? = null

    @JvmField
    @Volatile
    var serverUrl: String? = null

    @JvmField
    @Volatile
    var httpsPort: Int = RuntimeConfig.DEFAULT_HTTPS_PORT

    @JvmField
    @Volatile
    var csrfToken: String? = null

    @JvmField
    @Volatile
    var lastError: String? = null

    @JvmField
    @Volatile
    var restarting: Boolean = false

    @JvmField
    @Volatile
    var readyGeneration: Int = 0

    @JvmStatic
    fun setStateListener(listener: Runnable?) {
        stateListener = listener
    }

    @JvmStatic
    fun notifyChanged() {
        stateListener?.run()
    }
}
