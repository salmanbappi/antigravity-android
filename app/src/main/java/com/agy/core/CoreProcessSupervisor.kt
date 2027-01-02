package com.agy.core

import android.content.Context
import android.text.TextUtils
import android.util.Log
import com.agy.BuildConfig
import com.agy.log.CrashRecorder
import com.agy.log.LogRingBuffer
import com.agy.runtime.RuntimeManager
import com.agy.shell.RootResilience
import com.agy.util.CoreUrl
import com.agy.util.ErrorText
import com.agy.util.IoUtil
import com.agy.util.ProcessUtils
import com.agy.util.SensitiveDataRedactor
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileReader
import java.io.InputStream
import java.io.InputStreamReader

/** Supervises the core for its whole life with exponential backoff restarts. */
class CoreProcessSupervisor(
    context: Context,
    private val runtime: RuntimeManager,
    private val openUrlWatcher: OpenUrlWatcher,
    private val logBuffer: LogRingBuffer?,
    private val terminalListener: Runnable?,
) {
    private val appContext: Context = context.applicationContext

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopping = false
    private var worker: Thread? = null

    fun start() {
        stopping = false
        worker = Thread({ runCore() }, "CoreServerThread").also { it.start() }
    }

    fun stop() {
        stopping = true
        destroy(process)
        worker?.interrupt()
    }

    private fun runCore() {
        try {
            runCoreLoop()
        } finally {
            if (!stopping && terminalListener != null) {
                try {
                    terminalListener.run()
                } catch (e: Exception) {
                    Log.w(TAG, "terminal callback failed", e)
                }
            }
        }
    }

    private fun runCoreLoop() {
        var attempt = 0
        while (!stopping) {
            var log: CoreLogWriter.RotatingWriter? = CoreLogWriter.open(appContext.filesDir)
            var errLog: CoreLogWriter.RotatingWriter? =
                CoreLogWriter.open(appContext.filesDir, "core_stderr.log", CoreLogWriter.STDERR_MAX_BYTES)
            try {
                CoreRuntimeState.lastError = null
                CoreRuntimeState.restarting = false
                CoreRuntimeState.notifyChanged()
                CoreLogWriter.writeLine(log, "\n=== Antigravity Core Launch (attempt ${attempt + 1}) ===")
                val proc = CoreLauncher.launch(runtime, appContext.filesDir)
                process = proc

                val streamWriter = log
                val errWriter = errLog
                val streamer = Thread({ pumpStream(proc.inputStream, streamWriter, true, false) }, "CoreStreamThread")
                    .apply { isDaemon = true; start() }
                val errStreamer = Thread({ pumpStream(proc.errorStream, errWriter, false, true) }, "CoreStderrThread")
                    .apply { isDaemon = true; start() }

                if (!waitForReady(proc, log)) {
                    if (stopping) break
                    try {
                        streamer.join(1000)
                        errStreamer.join(500)
                    } catch (_: InterruptedException) {
                    }
                    CoreLogWriter.closeQuietly(errLog)
                    errLog = null
                    val code = ProcessUtils.exitCode(proc)
                    CoreReadyProbe.resetSessionCert()
                    if (CoreRuntimeState.lastError == null) {
                        CoreRuntimeState.lastError =
                            "core did not become ready within ${CoreReadyProbe.READY_TIMEOUT_MS}ms" +
                                if (code != -1) " (exit code $code${describeExitCode(code, appContext.filesDir)})" else ""
                        CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                    }
                    destroy(proc)
                    attempt++
                    val tail = getLastLinesFromLog(appContext.filesDir, 15)
                    if (attempt > CoreRestartPolicy.MAX_RESTARTS) {
                        CoreRuntimeState.restarting = false
                        CoreRuntimeState.lastError =
                            "core failed to start after ${CoreRestartPolicy.MAX_RESTARTS} attempts " +
                                "(last exit code $code${describeExitCode(code, appContext.filesDir)})" +
                                if (tail.isEmpty()) "" else "\n--- core.log tail ---\n$tail"
                        CoreRuntimeState.notifyChanged()
                        CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                        CrashRecorder.recordCrash(appContext, code, 0, CoreRuntimeState.lastError, logBuffer)
                        break
                    }
                    val delay = CoreRestartPolicy.delayFor(attempt)
                    CoreRuntimeState.restarting = true
                    CoreRuntimeState.lastError =
                        "core startup failed (code $code${describeExitCode(code, appContext.filesDir)}); " +
                            "retrying in ${delay / 1000}s (attempt $attempt/${CoreRestartPolicy.MAX_RESTARTS})" +
                            if (tail.isEmpty()) "" else "\n--- core.log tail ---\n$tail"
                    CoreRuntimeState.notifyChanged()
                    Log.w(TAG, CoreRuntimeState.lastError.orEmpty())
                    CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                    CrashRecorder.recordCrash(appContext, code, 0, CoreRuntimeState.lastError, logBuffer)
                    CoreLogWriter.closeQuietly(log)
                    log = null
                    sleepInterruptible(delay)
                    continue
                }

                val readyAt = System.currentTimeMillis()
                try {
                    proc.waitFor()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                if (stopping) break
                try {
                    streamer.join(1000)
                    errStreamer.join(500)
                } catch (_: InterruptedException) {
                }
                CoreLogWriter.closeQuietly(errLog)
                errLog = null

                val code = ProcessUtils.exitCode(proc)
                CoreReadyProbe.resetSessionCert()
                if (System.currentTimeMillis() - readyAt >= CoreRestartPolicy.SUSTAINED_READY_MS) {
                    attempt = 0
                }
                CoreRuntimeState.serverUrl = null
                attempt++
                val exitDesc = describeExitCode(code, appContext.filesDir)
                val tail = getLastLinesFromLog(appContext.filesDir, 15)
                if (attempt > CoreRestartPolicy.MAX_RESTARTS) {
                    CoreRuntimeState.restarting = false
                    CoreRuntimeState.lastError =
                        "core crashed ${CoreRestartPolicy.MAX_RESTARTS} times; giving up (last exit code $code$exitDesc)" +
                            if (tail.isEmpty()) "" else "\n--- core.log tail ---\n$tail"
                    CoreRuntimeState.notifyChanged()
                    CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                    CrashRecorder.recordCrash(appContext, code, System.currentTimeMillis() - readyAt, CoreRuntimeState.lastError, logBuffer)
                    break
                }
                val delay = CoreRestartPolicy.delayFor(attempt)
                CoreRuntimeState.restarting = true
                CoreRuntimeState.lastError =
                    "core exited unexpectedly (code $code$exitDesc); restarting in ${delay / 1000}s " +
                        "(attempt $attempt/${CoreRestartPolicy.MAX_RESTARTS})" +
                        if (tail.isEmpty()) "" else "\n--- core.log tail ---\n$tail"
                CoreRuntimeState.notifyChanged()
                Log.w(TAG, CoreRuntimeState.lastError.orEmpty())
                CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                CrashRecorder.recordCrash(appContext, code, System.currentTimeMillis() - readyAt, CoreRuntimeState.lastError, logBuffer)
                CoreLogWriter.closeQuietly(log)
                log = null
                sleepInterruptible(delay)
            } catch (e: Exception) {
                if (stopping) break
                Log.e(TAG, "core start failed", e)
                CoreRuntimeState.lastError = ErrorText.describe(e)
                CoreRuntimeState.notifyChanged()
                CoreLogWriter.writeLine(log, "core start failed: ${CoreRuntimeState.lastError}")
                break
            } finally {
                CoreLogWriter.closeQuietly(errLog)
                CoreLogWriter.closeQuietly(log)
            }
        }
    }

    private fun waitForReady(proc: Process, log: CoreLogWriter.RotatingWriter?): Boolean {
        val start = System.currentTimeMillis()
        val csrf = runtime.getCsrfToken()
        val port = CoreRuntimeState.httpsPort
        while (System.currentTimeMillis() - start < CoreReadyProbe.READY_TIMEOUT_MS) {
            if (stopping) return false
            if (!ProcessUtils.isAlive(proc)) {
                val code = ProcessUtils.exitCode(proc)
                CoreReadyProbe.resetSessionCert()
                ProcessUtils.sleep(200)
                val lastLogs = getLastLinesFromLog(appContext.filesDir, 10)
                CoreRuntimeState.lastError =
                    "core process exited before it became ready (exit code $code)" +
                        if (lastLogs.isEmpty()) "" else "\n--- core.log tail ---\n$lastLogs"
                CoreRuntimeState.notifyChanged()
                CoreLogWriter.writeLine(log, CoreRuntimeState.lastError)
                return false
            }
            if (CoreReadyProbe.probeOnce(appContext, port)) {
                if (!ProcessUtils.isAlive(proc)) {
                    CoreReadyProbe.resetSessionCert()
                    return false
                }
                CoreRuntimeState.serverUrl = CoreUrl.startUrl(port, csrf)
                CoreRuntimeState.lastError = null
                CoreRuntimeState.restarting = false
                CoreRuntimeState.readyGeneration++
                CoreRuntimeState.notifyChanged()
                val readyStatus = "core ready on 127.0.0.1:$port"
                Log.i(TAG, readyStatus)
                CoreLogWriter.writeLine(log, readyStatus)
                WakeLockHolder.getShared().endBootLease(appContext)
                RootResilience.applyProtectionAsync(appContext, null, 500L)
                return true
            }
        }
        return false
    }

    private fun pumpStream(
        input: InputStream,
        target: CoreLogWriter.RotatingWriter?,
        watchOpenUrl: Boolean,
        stderr: Boolean,
    ) {
        try {
            BufferedReader(InputStreamReader(input)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val raw = line ?: continue
                    WakeLockHolder.getShared().renewLeaseThrottled(appContext, WakeLockHolder.ACTIVITY_LEASE_MS, 5000L)
                    val safeLine = SensitiveDataRedactor.redactLine(raw)
                    if (stderr) {
                        Log.w(TAG, "[stderr] $safeLine")
                        CoreLogWriter.writeRedactedLine(target, safeLine)
                    } else {
                        if (BuildConfig.DEBUG) Log.d(TAG, safeLine.orEmpty())
                        logBuffer?.appendLine(safeLine)
                        CoreLogWriter.writeRedactedLine(target, safeLine)
                    }
                    if (watchOpenUrl) openUrlWatcher.handleStreamLine(raw)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "${if (stderr) "stderr" else "log"} stream ended", e)
        }
    }

    private fun sleepInterruptible(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (!stopping) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) return
            ProcessUtils.sleep(left.coerceAtMost(250))
        }
    }

    companion object {
        private const val TAG = "CoreProcessSupervisor"

        private fun destroy(proc: Process?) {
            CoreReadyProbe.resetSessionCert()
            if (proc != null) {
                try {
                    proc.destroy()
                } catch (_: Exception) {
                }
                try {
                    proc.destroyForcibly()
                } catch (_: Exception) {
                }
            }
            CoreLauncher.killOrphanCoreProcesses()
        }

        private fun getLastLinesFromLog(filesDir: File, maxLines: Int): String =
            tailFile(File(filesDir, "logs/core.log"), maxLines)

        private fun getStderrLogTail(filesDir: File, maxLines: Int): String =
            tailFile(File(filesDir, "logs/core_stderr.log"), maxLines)

        private fun tailFile(file: File, maxLines: Int): String {
            if (!file.isFile || file.length() == 0L) return ""
            val lines = ArrayList<String>()
            try {
                BufferedReader(FileReader(file)).use { br ->
                    var l: String?
                    while (br.readLine().also { l = it } != null) {
                        lines.add(SensitiveDataRedactor.redactLine(l).orEmpty())
                        if (lines.size > maxLines) lines.removeAt(0)
                    }
                }
            } catch (_: Exception) {
            }
            return TextUtils.join("\n", lines)
        }

        private fun getSigillLogTail(filesDir: File): String {
            var sigillFile = File(filesDir, "logs/sigill.log")
            if (!sigillFile.isFile || sigillFile.length() == 0L) {
                sigillFile = File(filesDir, "sigill.log")
            }
            if (!sigillFile.isFile || sigillFile.length() == 0L) return ""
            return try {
                FileInputStream(sigillFile).use { IoUtil.readAll(it, "UTF-8").trim() }
            } catch (_: Exception) {
                ""
            }
        }

        private fun describeExitCode(code: Int, filesDir: File): String {
            var base = when (code) {
                2 -> " [fatal error / runtime.throw]"
                137 -> " [SIGKILL / system Out-Of-Memory LMK]"
                139 -> " [SIGSEGV / segmentation fault]"
                134 -> " [SIGABRT / abort]"
                132 -> " [SIGILL / illegal instruction]"
                143 -> " [SIGTERM / terminated]"
                else -> ""
            }
            if (code != 0) {
                val sigill = getSigillLogTail(filesDir)
                if (sigill.isNotEmpty()) base += " - $sigill"
                val stderrTail = getStderrLogTail(filesDir, 50)
                if (stderrTail.isNotEmpty()) base += " | stderr: $stderrTail"
            }
            return base
        }
    }
}
