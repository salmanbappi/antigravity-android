package com.agy.runtime

import android.content.Context
import android.util.Log
import com.agy.core.CoreEnvironment
import com.agy.core.CoreRuntimeState
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Unpacks the bundled native runtime and web UI, verifies manifest hashes, and describes core launch. */
class RuntimeManager(context: Context) {
    private val appContext: Context = context.applicationContext
    private val csrfToken: String = UUID.randomUUID().toString()
    private val paths = RuntimePaths(context)
    private val network = NetworkMonitorHolder(context)
    private val envInstallStarted = AtomicBoolean(false)

    fun appContext(): Context = appContext
    fun getHttpsPort(): Int = RuntimeConfig.httpsPort(appContext)
    fun getCsrfToken(): String = csrfToken
    fun getRuntimeDir(): File = paths.getRuntimeDir()
    fun getWebDir(): File = paths.getWebDir()
    fun getBinDir(): File = paths.getBinDir()
    fun getLibDir(): File = paths.getLibDir()
    fun getCertFile(): File = paths.getCertFile()
    fun getGeminiDir(): File = paths.getGeminiDir()
    fun getAppDataDir(): File = paths.getAppDataDir()
    fun getProjectsDir(): File = paths.getProjectsDir()
    fun getConfigPluginsDir(): File = paths.getConfigPluginsDir()

    @Synchronized
    fun installCore() {
        CoreInstaller.installCore(this)
    }

    fun installEnvInBackground() {
        EnvInstallScheduler.schedule(this, envInstallStarted)
    }

    fun coreCommand(): Array<String> {
        val bin = getBinDir()
        val lib = getLibDir()
        val loader = File(bin, RuntimePaths.LOADER_NAME)
        val core = File(bin, RuntimePaths.CORE_NAME)
        val lseCompat = File(lib, "liblse_compat.so")
        check(loader.isFile) { "glibc loader missing: $loader" }
        check(core.isFile) { "core binary missing: $core" }

        val cmd = ArrayList<String>()
        cmd.add(loader.absolutePath)
        cmd.add("--library-path")
        cmd.add(lib.absolutePath)
        if (lseCompat.isFile) {
            cmd.add("--preload")
            cmd.add(lseCompat.absolutePath)
        }
        cmd.add(core.absolutePath)
        cmd.add("--standalone")
        cmd.add("--override_ide_name")
        cmd.add("antigravity")
        cmd.add("--subclient_type")
        cmd.add("hub")
        cmd.add("--override_ide_version")
        cmd.add(CORE_VERSION)
        cmd.add("--override_user_agent_name")
        cmd.add("antigravity")
        cmd.add("--https_server_port")
        cmd.add(getHttpsPort().toString())
        cmd.add("--csrf_token")
        cmd.add(csrfToken)
        cmd.add("--app_data_dir")
        cmd.add(RuntimePaths.APP_DATA_DIR_NAME)
        cmd.add("--web_bundle_path")
        cmd.add(getWebDir().absolutePath)
        if (CoreEnvironment.isSidecarsSupported(appContext)) {
            Log.i(TAG, "Device hardware meets requirements; enabling sidecars (Automations)")
            cmd.add("--enable_sidecars")
        } else {
            Log.i(TAG, "Device hardware is constrained; sidecars disabled for stability")
        }
        return cmd.toTypedArray()
    }

    fun applyEnvironment(pb: ProcessBuilder) {
        CoreEnvironment.apply(this, pb)
    }

    fun startNetworkMonitor() {
        network.start()
    }

    fun stopNetworkMonitor() {
        network.unregister()
    }

    @Synchronized
    fun refreshNetwork() {
        writeNetworkConfig()
        if (CoreRuntimeState.serverUrl != null) {
            Log.d(TAG, "network changed; rewrote DNS config (core stays up)")
        } else {
            Log.d(TAG, "network changed; DNS config refreshed")
        }
    }

    @Synchronized
    fun writeNetworkConfig() {
        NetworkConfigWriter.write(appContext)
    }

    companion object {
        private const val TAG = "RuntimeManager"
        const val CORE_VERSION = RuntimeConfig.CORE_VERSION
    }
}
