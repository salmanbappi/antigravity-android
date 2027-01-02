package com.agy.core

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.agy.BuildConfig
import com.agy.gateway.SystemGatewayServer
import com.agy.log.LogRingBuffer
import com.agy.runtime.RuntimeManager
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/** Foreground host for the patched core (language_server). */
class CoreServerService : Service() {
    private var runtime: RuntimeManager? = null
    private var wakeLock: WakeLockHolder? = null
    private var openUrlWatcher: OpenUrlWatcher? = null
    private var supervisor: CoreProcessSupervisor? = null
    private var logBuffer: LogRingBuffer? = null
    private var gatewayServer: SystemGatewayServer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        val rm = RuntimeManager(this).also { runtime = it }
        val buf = LogRingBuffer().also { logBuffer = it }
        gatewayServer = SystemGatewayServer(this, buf, BuildConfig.GATEWAY_PORT).apply { start() }

        Log.i(
            TAG,
            "state paths: HOME=${filesDir.absolutePath} appData=${rm.getAppDataDir().absolutePath} " +
                "projects=${rm.getProjectsDir().absolutePath} runtime=${rm.getRuntimeDir().absolutePath}",
        )
        CoreRuntimeState.httpsPort = rm.getHttpsPort()
        CoreRuntimeState.csrfToken = rm.getCsrfToken()
        CoreRuntimeState.restarting = false
        CoreRuntimeState.lastError = null
        CoreRuntimeState.serverUrl = null

        ForegroundNotification.start(this)
        wakeLock = WakeLockHolder.getShared().apply { setServiceActive(this@CoreServerService, true) }

        val watcher = OpenUrlWatcher(this).also {
            openUrlWatcher = it
            it.start()
        }

        pruneStaleHubFilesAsync(rm.getAppDataDir())

        supervisor = CoreProcessSupervisor(this, rm, watcher, buf) { onSupervisorTerminated() }.apply {
            start()
        }

        startBackgroundDaemon()
    }

    private fun startBackgroundDaemon() {
        Thread({
            try {
                Thread.sleep(1500)
                runDaemonCommand("start", 3000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start agy-daemon: ${e.message}")
            }
        }, "AgyDaemonStarter").start()
    }

    private fun stopBackgroundDaemon() {
        runDaemonCommand("stop", 2000L)
    }

    private fun runDaemonCommand(action: String, timeoutMs: Long) {
        try {
            val files = filesDir
            val wrapper = File(files, "runtime/bin/agy-daemon")
            val direct = File(files, "usr/bin/agy-daemon")
            val target = when {
                wrapper.canExecute() -> wrapper
                direct.canExecute() -> direct
                else -> return
            }
            Log.i(TAG, "Running agy-daemon $action via ${target.name}")
            val home = files.absolutePath
            val prefix = "$home/usr"
            val pb = ProcessBuilder(target.absolutePath, action).apply {
                directory(files)
                redirectErrorStream(true)
                environment().apply {
                    put("HOME", home)
                    put("PREFIX", prefix)
                    put("TMPDIR", cacheDir.absolutePath)
                    put("AGY_APPLICATION_ID", packageName)
                    put("LD_LIBRARY_PATH", "$prefix/lib")
                    put("PATH", "$home/runtime/bin:$prefix/bin:/system/bin:${System.getenv("PATH")}")
                }
            }
            val p = pb.start()
            val out = StringBuilder()
            try {
                BufferedReader(InputStreamReader(p.inputStream, StandardCharsets.UTF_8)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null && out.length < 2048) {
                        if (out.isNotEmpty()) out.append('\n')
                        out.append(line)
                    }
                }
            } catch (_: Exception) {
            }
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "agy-daemon $action timed out after ${timeoutMs}ms; destroying forcibly")
                p.destroyForcibly()
                return
            }
            val code = p.exitValue()
            if (code != 0) {
                val msg = "agy-daemon $action failed (exit $code): $out"
                Log.w(TAG, msg)
                logBuffer?.append("daemon", "WARN", msg)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to $action agy-daemon: ${e.message}")
        }
    }

    private fun pruneStaleHubFilesAsync(appDataDir: File) {
        val daemonDir = File(appDataDir, "daemon")
        Thread({ pruneStaleHubFiles(daemonDir) }, "AgyHubPruner").apply {
            isDaemon = true
            start()
        }
    }

    private fun onSupervisorTerminated() {
        mainHandler.post {
            if (destroyed) return@post
            CoreRuntimeState.serverUrl = null
            CoreRuntimeState.restarting = false
            if (CoreRuntimeState.lastError == null) {
                CoreRuntimeState.lastError = "core supervisor stopped unexpectedly"
            }
            CoreRuntimeState.notifyChanged()
            wakeLock?.release()
            runtime?.stopNetworkMonitor()
            openUrlWatcher?.stop()
            ForegroundNotification.update(this, "Core stopped — open app to retry")
        }
    }

    override fun onDestroy() {
        stopBackgroundDaemon()
        gatewayServer?.stop()
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        supervisor?.stop()
        openUrlWatcher?.stop()
        wakeLock?.release()
        runtime?.stopNetworkMonitor()
        CoreRuntimeState.serverUrl = null
        CoreRuntimeState.lastError = null
        CoreRuntimeState.restarting = false
        CoreRuntimeState.notifyChanged()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "CoreServer"

        private fun pruneStaleHubFiles(daemonDir: File?) {
            if (daemonDir == null || !daemonDir.isDirectory) return
            val files = daemonDir.listFiles() ?: return
            var removed = 0
            for (f in files) {
                val name = f.name
                if (!f.isFile || !name.startsWith("hub_") || !name.endsWith(".json")) continue
                if (!isHubFilePidAlive(f) && f.delete()) removed++
            }
            if (removed > 0) Log.i(TAG, "Pruned $removed stale hub discovery file(s)")
        }

        private fun isHubFilePidAlive(hubFile: File): Boolean {
            return try {
                val buf = ByteArray(4096)
                val n = FileInputStream(hubFile).use { it.read(buf) }
                if (n <= 0) return false
                val pid = JSONObject(String(buf, 0, n, StandardCharsets.UTF_8)).optInt("pid", -1)
                if (pid <= 0) return false
                val cmdFile = File("/proc/$pid/cmdline")
                if (!cmdFile.isFile || !cmdFile.canRead()) return false
                val cmdBuf = ByteArray(512)
                val cn = FileInputStream(cmdFile).use { it.read(cmdBuf) }
                if (cn <= 0) return false
                val cmd = String(cmdBuf, 0, cn, StandardCharsets.UTF_8)
                cmd.contains("language_server") || cmd.contains("libloader")
            } catch (_: Throwable) {
                false
            }
        }
    }
}
