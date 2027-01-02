package com.agy.gateway.handlers

import android.content.Context
import android.util.Log
import com.agy.BuildConfig
import com.agy.core.CoreEnvironment
import com.agy.log.CommandHistory
import com.agy.log.CommandRecord
import com.agy.log.LogRingBuffer
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Handles command execution requests with bounded concurrency, output caps, and force termination. */
class ExecHandler(
    context: Context,
    private val history: CommandHistory?,
    private val logBuffer: LogRingBuffer?,
) {
    private val context: Context = context.applicationContext
    private val execSlots = Semaphore(MAX_CONCURRENT_EXECS)

    fun handle(payload: JSONObject): JSONObject {
        val cmd = payload.optString("cmd", "").trim()
        val source = payload.optString("source", "agent")
        val timeoutMs = payload.optLong("timeout_ms", 30000).coerceIn(100L, 300000L)
        val useRish = payload.optBoolean("rish", false)
        val cwdPath = payload.optString("cwd", context.filesDir.absolutePath)

        val cmdId = "cmd_${System.currentTimeMillis()}_${UUID.randomUUID().toString().substring(0, 4)}"
        val startTime = System.currentTimeMillis()

        if (cmd.isEmpty()) return errorResponse("empty command")

        val acquired = try {
            execSlots.tryAcquire(500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquired) return errorResponse("exec concurrency limit reached")

        if (BuildConfig.DEBUG) {
            val startMsg = "[EXEC] START [$cmdId] (source=$source): $cmd"
            Log.d(TAG, startMsg)
            logBuffer?.append("exec", "DEBUG", startMsg)
        }

        var exitCode = -1
        val stdoutBuf = StringBuilder()
        val stderrBuf = StringBuilder()
        var status = "ERROR"
        var proc: Process? = null

        try {
            val pb = if (useRish) {
                ProcessBuilder(resolveRishPath(), "-c", cmd)
            } else {
                ProcessBuilder("/system/bin/sh", "-c", cmd)
            }
            val cwd = File(cwdPath)
            if (cwd.isDirectory) pb.directory(cwd)

            val home = context.filesDir.absolutePath
            val prefix = "$home/usr"
            pb.environment().apply {
                put("HOME", home)
                put("PREFIX", prefix)
                put("TMPDIR", context.cacheDir.absolutePath)
                put("PATH", "$home/runtime/bin:$prefix/bin:/system/bin:${System.getenv("PATH")}")
                put("RISH_APPLICATION_ID", context.packageName)
                if (useRish) {
                    remove("LD_LIBRARY_PATH")
                    remove("LD_PRELOAD")
                } else {
                    put("LD_LIBRARY_PATH", "$prefix/lib")
                    put("TERMINFO", "$prefix/share/terminfo")
                    put("OPENSSL_CONF", "$prefix/etc/tls/openssl.cnf")
                    CoreEnvironment.applyTlsEnv(this, File(prefix, "etc/tls/cert.pem"), context.cacheDir)
                    put("GIT_CONFIG_NOSYSTEM", "1")
                    put("GIT_ATTR_NOSYSTEM", "1")
                }
            }

            proc = pb.start()
            val outStream = proc.inputStream
            val errStream = proc.errorStream
            val outThread = Thread({ drainStream(outStream, stdoutBuf) }, "StdoutDrain").apply { start() }
            val errThread = Thread({ drainStream(errStream, stderrBuf) }, "StderrDrain").apply { start() }

            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (finished) {
                exitCode = proc.exitValue()
                status = if (exitCode == 0) "SUCCESS" else "FAILED"
            } else {
                proc.destroy()
                if (!proc.waitFor(200, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
                status = "TIMEOUT"
                stderrBuf.append("\n[Process timed out after ").append(timeoutMs).append("ms]")
            }
            outThread.join(500)
            errThread.join(500)
        } catch (e: Exception) {
            status = "ERROR"
            stderrBuf.append("\nExecution exception: ").append(e.message)
            Log.w(TAG, "exec error: ${e.message}")
        } finally {
            try {
                proc?.destroyForcibly()
            } catch (_: Exception) {
            }
            execSlots.release()
        }

        val durationMs = System.currentTimeMillis() - startTime
        val stdoutStr = stdoutBuf.toString().trim()
        val stderrStr = stderrBuf.toString().trim()

        val record = CommandRecord(cmdId, startTime, cmd, exitCode, durationMs, stdoutStr, stderrStr, status, source)
        history?.record(record)

        if (BuildConfig.DEBUG) {
            val endMsg = "[EXEC] DONE [$cmdId] (exit=$exitCode, ${durationMs}ms, status=$status)"
            Log.d(TAG, endMsg)
            logBuffer?.append("exec", if (exitCode == 0) "INFO" else "WARN", endMsg)
            if (stderrStr.isNotEmpty()) {
                logBuffer?.append("exec", "WARN", "[stderr] $stderrStr")
            }
        }

        return record.toJson().apply {
            try {
                put("ok", status == "SUCCESS")
            } catch (_: Exception) {
            }
        }
    }

    private fun resolveRishPath(): String {
        val files = context.filesDir
        val candidates = arrayOf(
            File(files, "usr/bin/rish"),
            File(files, "runtime/bin/rish"),
            File(files, "bin/rish"),
        )
        return candidates.firstOrNull { it.exists() && it.canExecute() }?.absolutePath
            ?: candidates.firstOrNull { it.exists() }?.absolutePath
            ?: candidates[0].absolutePath
    }

    companion object {
        private const val TAG = "ExecHandler"
        private const val MAX_CONCURRENT_EXECS = 2
        private const val MAX_OUTPUT_CHARS = 256 * 1024

        private fun errorResponse(message: String): JSONObject = JSONObject().apply {
            try {
                put("ok", false)
                put("error", message)
            } catch (_: Exception) {
            }
        }

        private fun drainStream(input: InputStream, out: StringBuilder) {
            var truncated = false
            try {
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (truncated) continue
                        val cur = line ?: continue
                        if (out.length + cur.length + 1 > MAX_OUTPUT_CHARS) {
                            truncated = true
                            out.append("\n...[output truncated at ").append(MAX_OUTPUT_CHARS).append(" chars]")
                            continue
                        }
                        if (out.isNotEmpty()) out.append('\n')
                        out.append(cur)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}
