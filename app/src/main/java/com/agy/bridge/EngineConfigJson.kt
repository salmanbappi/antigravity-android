package com.agy.bridge

import android.content.Context
import com.agy.runtime.RuntimeConfig
import com.agy.runtime.RuntimeManager
import com.agy.shell.RootBridge
import com.agy.shell.ShizukuBridge
import org.json.JSONObject

/** Serializes the app config object injected as window.__APP_CONFIG__. */
class EngineConfigJson(
    private val appContext: Context,
    private val runtime: RuntimeManager,
    private val engine: EngineBridge,
    private val shizuku: ShizukuBridge,
    root: RootBridge?,
    private val theme: ThemeBridge
) {
    private val root: RootBridge = root ?: RootBridge.getShared(appContext)

    constructor(
        appContext: Context,
        runtime: RuntimeManager,
        engine: EngineBridge,
        shizuku: ShizukuBridge,
        theme: ThemeBridge
    ) : this(appContext, runtime, engine, shizuku, RootBridge.getShared(appContext), theme)

    fun get(): String {
        return try {
            val rootInfo = root.getCachedOrFastInfo()
            JSONObject().apply {
                put("productName", "antigravity-app")
                put("csrfToken", engine.getCsrfToken())
                put("appVersion", RuntimeConfig.APP_VERSION_NAME)
                put("appVersionCode", RuntimeConfig.APP_VERSION_CODE)
                put("coreVersion", RuntimeConfig.CORE_VERSION)
                put("releaseChannel", if (RuntimeConfig.DEBUG) "dev" else "stable")
                put("devMode", RuntimeConfig.DEBUG)
                put("enginePort", runtime.getHttpsPort())
                put("engineBaseUrl", engine.getBaseUrl())
                put("filesDir", appContext.filesDir.absolutePath)
                put("runtimeDir", runtime.getRuntimeDir().absolutePath)
                put("home", appContext.filesDir.absolutePath)
                put("tmpDir", appContext.cacheDir.absolutePath)
                put("appDataDir", runtime.getAppDataDir().absolutePath)
                put("shizukuAvailable", shizuku.isAvailable())
                put("rootAvailable", rootInfo.granted)
                put("rootManager", rootInfo.managerType)
                put("rootVersion", rootInfo.suVersion)
                put("rootMountMaster", rootInfo.mountMasterSupported)
                put("rootGuidance", rootInfo.guidance)
                put("theme", theme.getTheme())
            }.toString()
        } catch (_: Exception) {
            "{}"
        }
    }
}
