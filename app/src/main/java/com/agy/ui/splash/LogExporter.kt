package com.agy.ui.splash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.widget.Toast
import com.agy.core.CoreRuntimeState
import com.agy.runtime.RuntimeConfig
import com.agy.util.AppFileProvider
import com.agy.util.SensitiveDataRedactor
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Collects diagnostics and core logs for user export and debugging. */
object LogExporter {

    private val UTF8: Charset = Charset.forName("UTF-8")
    private const val MAX_LOG_BYTES = 300_000

    @JvmStatic
    fun collectDiagnostics(context: Context?): String {
        val sb = StringBuilder()
        sb.append("=== Antigravity Diagnostics ===\n")
        sb.append("Timestamp: ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            .append("\n")
        var verName = RuntimeConfig.APP_VERSION_NAME
        var verCode = RuntimeConfig.APP_VERSION_CODE.toLong()
        if (context != null) {
            try {
                val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                verName = pi.versionName
                @Suppress("DEPRECATION")
                verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pi.longVersionCode
                } else {
                    pi.versionCode.toLong()
                }
            } catch (_: Exception) {
            }
        }
        sb.append("App Version: ").append(verName).append(" (versionCode ").append(verCode).append(")\n")
        sb.append("Core Version: ").append(RuntimeConfig.CORE_VERSION).append("\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" (").append(Build.DEVICE).append(")\n")
        sb.append("Android OS: ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Supported ABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append("\n")
        sb.append("Last Error: ").append(
            if (CoreRuntimeState.lastError != null) {
                SensitiveDataRedactor.redactLine(CoreRuntimeState.lastError)
            } else {
                "none"
            }
        ).append("\n")
        sb.append("Server URL: ").append(
            if (CoreRuntimeState.serverUrl != null) {
                SensitiveDataRedactor.safeUrl(CoreRuntimeState.serverUrl)
            } else {
                "none"
            }
        ).append("\n")
        sb.append("\n=== Core Log (files/logs/core.log) ===\n")

        if (context == null) {
            sb.append("(context is null; cannot locate log file)\n")
            return sb.toString()
        }

        val logFile = File(context.filesDir, "logs/core.log")
        if (!logFile.exists() || logFile.length() == 0L) {
            sb.append("(logs/core.log is empty or does not exist)\n")
        } else {
            try {
                val len = logFile.length()
                val skipBytes = maxOf(0L, len - MAX_LOG_BYTES)
                FileInputStream(logFile).use { fis ->
                    if (skipBytes > 0) {
                        val skipped = fis.skip(skipBytes)
                        sb.append("... [truncated ").append(skipped).append(" bytes; showing last ")
                            .append(len - skipped).append(" bytes of ").append(len).append(" total] ...\n")
                    }
                    BufferedReader(InputStreamReader(fis, UTF8)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            sb.append(SensitiveDataRedactor.redactLine(line)).append("\n")
                        }
                    }
                }
            } catch (e: Exception) {
                sb.append("Error reading log file: ").append(e.message).append("\n")
            }
        }

        val errFile = File(context.filesDir, "logs/core_stderr.log")
        if (errFile.exists() && errFile.length() > 0L) {
            sb.append("\n=== Core Stderr Head (files/logs/core_stderr.log) ===\n")
            try {
                BufferedReader(InputStreamReader(FileInputStream(errFile), UTF8)).use { reader ->
                    var line: String?
                    var count = 0
                    while (reader.readLine().also { line = it } != null && count++ < 15) {
                        sb.append(SensitiveDataRedactor.redactLine(line)).append("\n")
                    }
                }
            } catch (_: Exception) {
            }
        }

        var sigillLog = File(context.filesDir, "logs/sigill.log")
        if (!sigillLog.exists() || sigillLog.length() == 0L) {
            sigillLog = File(context.filesDir, "sigill.log")
        }
        if ((!sigillLog.exists() || sigillLog.length() == 0L) &&
            File("/data/data/com.agy/files/logs/sigill.log").exists()
        ) {
            sigillLog = File("/data/data/com.agy/files/logs/sigill.log")
        }
        if (sigillLog.exists() && sigillLog.length() > 0L) {
            sb.append("\n=== SIGILL Log (files/logs/sigill.log) ===\n")
            try {
                BufferedReader(InputStreamReader(FileInputStream(sigillLog), UTF8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        sb.append(line).append("\n")
                    }
                }
            } catch (e: Exception) {
                sb.append("Error reading sigill log: ").append(e.message).append("\n")
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun copyToClipboard(context: Context?) {
        if (context == null) {
            return
        }
        try {
            val report = collectDiagnostics(context)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                val clip = ClipData.newPlainText("Antigravity Logs", report)
                cm.setPrimaryClip(clip)
                Toast.makeText(context, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to copy logs: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun saveAndShare(context: Context?) {
        if (context == null) {
            return
        }
        try {
            val report = collectDiagnostics(context)
            var savedFile: File? = null

            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val target = File(downloadsDir, "antigravity-core.log")
                try {
                    OutputStreamWriter(FileOutputStream(target), UTF8).use { writer ->
                        writer.write(report)
                        savedFile = target
                    }
                } catch (_: Exception) {
                }
            }

            if (savedFile == null) {
                val direct = File(Environment.getExternalStorageDirectory(), "Download/antigravity-core.log")
                try {
                    OutputStreamWriter(FileOutputStream(direct), UTF8).use { writer ->
                        writer.write(report)
                        savedFile = direct
                    }
                } catch (_: Exception) {
                }
            }

            if (savedFile == null) {
                val appExternal = context.getExternalFilesDir(null)
                if (appExternal != null && (appExternal.exists() || appExternal.mkdirs())) {
                    val target = File(appExternal, "antigravity-core.log")
                    try {
                        OutputStreamWriter(FileOutputStream(target), UTF8).use { writer ->
                            writer.write(report)
                            savedFile = target
                        }
                    } catch (_: Exception) {
                    }
                }
            }

            if (savedFile != null) {
                Toast.makeText(context, "Logs saved to ${savedFile!!.absolutePath}", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, "Could not write logs to Downloads", Toast.LENGTH_SHORT).show()
            }

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Antigravity Logs")
                if (report.length < MAX_LOG_BYTES) {
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(sendIntent, "Share logs").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to export logs: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Exports and archives the user's projects directory to external storage so data is never lost. */
    @JvmStatic
    fun exportProjects(context: Context?) {
        if (context == null) {
            return
        }
        val projectsDir = File(context.filesDir, "projects")
        if (!projectsDir.exists() || !projectsDir.isDirectory) {
            Toast.makeText(context, "No projects directory found to backup", Toast.LENGTH_SHORT).show()
            return
        }
        val children = projectsDir.listFiles()
        if (children == null || children.isEmpty()) {
            Toast.makeText(context, "Projects directory is empty", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            var savedZip: File? = null
            val zipName = "antigravity-projects-backup-" +
                SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"

            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val target = File(downloadsDir, zipName)
                if (writeZip(projectsDir, target)) {
                    savedZip = target
                }
            }

            if (savedZip == null) {
                val appExternal = context.getExternalFilesDir(null)
                if (appExternal != null && (appExternal.exists() || appExternal.mkdirs())) {
                    val target = File(appExternal, zipName)
                    if (writeZip(projectsDir, target)) {
                        savedZip = target
                    }
                }
            }

            if (savedZip != null) {
                Toast.makeText(context, "Projects backed up to ${savedZip.absolutePath}", Toast.LENGTH_LONG).show()
                try {
                    val uri = AppFileProvider.getUriForFile(context, savedZip)
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_SUBJECT, "Antigravity Projects Backup")
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val chooser = Intent.createChooser(sendIntent, "Backup Antigravity Projects").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                } catch (_: Exception) {
                }
            } else {
                Toast.makeText(context, "Could not write backup to storage", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to backup projects: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun writeZip(sourceDir: File, zipFile: File): Boolean {
        return try {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                addDirToZip(sourceDir, "", zos)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Throws(IOException::class)
    private fun addDirToZip(folder: File, parentPath: String, zos: ZipOutputStream) {
        val files = folder.listFiles() ?: return
        for (file in files) {
            val entryName = if (parentPath.isEmpty()) file.name else "$parentPath/${file.name}"
            if (file.isDirectory) {
                addDirToZip(file, entryName, zos)
            } else {
                zos.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { input ->
                    val buf = ByteArray(8192)
                    var len: Int
                    while (input.read(buf).also { len = it } > 0) {
                        zos.write(buf, 0, len)
                    }
                }
                zos.closeEntry()
            }
        }
    }
}
