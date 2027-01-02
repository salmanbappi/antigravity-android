package com.agy.bridge

import com.agy.core.CoreRuntimeState
import com.agy.runtime.RuntimeManager
import com.agy.util.CoreUrl

/** Read-only engine status exposed to the Web UI. */
class EngineBridge(private val runtime: RuntimeManager) {

    fun isReady(): Boolean = CoreRuntimeState.serverUrl != null

    fun getPort(): Int = runtime.getHttpsPort()

    fun getBaseUrl(): String {
        val url = CoreRuntimeState.serverUrl
        if (url != null) {
            val q = url.indexOf('?')
            return if (q >= 0) url.substring(0, q) else url
        }
        return CoreUrl.baseUrl(runtime.getHttpsPort())
    }

    fun getCsrfToken(): String? {
        val token = CoreRuntimeState.csrfToken
        return token ?: runtime.getCsrfToken()
    }
}
