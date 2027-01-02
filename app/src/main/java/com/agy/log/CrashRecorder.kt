package com.agy.log

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/** Captures, formats, and persists crash telemetry and diagnostics reports. */
object CrashRecorder {
    private const val TAG = "CrashRecorder"
    private const val MAX_CRASH_FILES = 10

    @Volatile
    private var latestCrash: JSONObject? = null

    @JvmStatic
    @Synchronized
    fun recordCrash(
        context: Context,
        exitCode: Int,
        uptimeMs: Long,
        errorDescription: String?,
        logBuffer: LogRingBuffer?,
    ): JSONObject {
        val report = JSONObject()
        try {
            val now = System.currentTimeMillis()
            report.put("timestamp", now)
            report.put("exit_code", exitCode)
            report.put("uptime_ms", uptimeMs)
            report.put("error", LogRedactor.redact(errorDescription))

            val rt = Runtime.getRuntime()
            val mem = JSONObject().apply {
                put("free_mb", rt.freeMemory() / (1024 * 1024))
                put("total_mb", rt.totalMemory() / (1024 * 1024))
                put("max_mb", rt.maxMemory() / (1024 * 1024))
            }
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    val mi = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(mi)
                    mem.put("sys_avail_mb", mi.availMem / (1024 * 1024))
                    mem.put("sys_total_mb", mi.totalMem / (1024 * 1024))
                }
            } catch (_: Throwable) {
            }
            report.put("memory", mem)

            val filesDir = context.filesDir
            val disk = JSONObject().apply {
                put("usable_mb", filesDir.usableSpace / (1024 * 1024))
                put("total_mb", filesDir.totalSpace / (1024 * 1024))
            }
            report.put("storage", disk)

            if (logBuffer != null) {
                val logArray = JSONArray()
                for (entry in logBuffer.getRecent(50)) {
                    logArray.put(LogRedactor.redact(entry.text))
                }
                report.put("log_tail", logArray)
            }

            latestCrash = report
            persistReport(context, report, now)
            CrashlyticsReporter.recordCoreExit(exitCode, uptimeMs, errorDescription)
        } catch (e: Exception) {
            Log.w(TAG, "failed to record crash: ${e.message}")
        }
        return report
    }

    @JvmStatic
    fun getLatestCrash(): JSONObject? = latestCrash

    private fun persistReport(context: Context, report: JSONObject, timestamp: Long) {
        try {
            val crashesDir = File(context.filesDir, "logs/crashes")
            if (!crashesDir.exists()) crashesDir.mkdirs()
            val crashFile = File(crashesDir, "crash_$timestamp.json")
            FileOutputStream(crashFile).use { fos ->
                fos.write(report.toString(2).toByteArray(StandardCharsets.UTF_8))
            }
            pruneOldCrashes(crashesDir, MAX_CRASH_FILES)
            Log.i(TAG, "Crash report persisted: ${crashFile.absolutePath}")
        } catch (e: Exception) {
            Log.w(TAG, "failed to persist crash report: ${e.message}")
        }
    }

    private fun pruneOldCrashes(crashesDir: File, keep: Int) {
        val files = crashesDir.listFiles { _, name ->
            name.startsWith("crash_") && name.endsWith(".json")
        } ?: return
        if (files.size <= keep) return
        files.sortWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        for (i in 0 until (files.size - keep)) {
            files[i].delete()
        }
    }
}
