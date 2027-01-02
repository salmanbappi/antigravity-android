package com.agy.install

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.agy.util.AtomicFileWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.TimeUnit

/** Best-effort installation of declared default packages from the Termux repository. */
object SeedPackageInstaller {
    private const val TAG = "SeedPackageInstaller"
    private val RETRY_BACKOFF_MS = TimeUnit.HOURS.toMillis(6)
    private const val COMMAND_TIMEOUT_MINUTES = 20L
    private const val STATE_NAME = ".agy-env-seeds.properties"

    @JvmStatic
    fun installDefaults(context: Context, prefix: File, packages: List<String>?): Boolean {
        if (packages == null || packages.isEmpty()) return false
        val stateFile = File(context.filesDir, STATE_NAME)
        val state = readState(stateFile)
        val logFile = File(context.filesDir, "env-seed-install.log")
        if (logFile.isFile && logFile.length() > (1L shl 20)) logFile.delete()

        var changed = false
        var updated = false
        for (packageName in packages) {
            if (isPackageAvailable(context, prefix, packageName, logFile)) {
                state.setProperty("$packageName.status", "ready")
                continue
            }
            val lastAttempt = parseLong(state.getProperty("$packageName.lastAttempt"))
            val now = System.currentTimeMillis()
            if (lastAttempt > 0 && now - lastAttempt < RETRY_BACKOFF_MS) {
                Log.i(TAG, "$packageName install deferred by retry backoff")
                continue
            }
            if (!hasNetwork(context)) {
                state.setProperty("$packageName.status", "pending-network")
                writeState(stateFile, state)
                Log.i(TAG, "$packageName is a default seed; waiting for a network connection")
                continue
            }
            if (!updated) {
                if (!runPkg(context, prefix, "update")) {
                    Log.w(TAG, "pkg update failed; aborting seed package installation")
                    break
                }
                updated = true
            }
            state.setProperty("$packageName.lastAttempt", now.toString())
            state.setProperty("$packageName.status", "installing")
            writeState(stateFile, state)
            val installed = runPkg(context, prefix, "install", packageName) &&
                isPackageAvailable(context, prefix, packageName, logFile)
            if (installed) {
                state.setProperty("$packageName.status", "ready")
                state.remove("$packageName.lastAttempt")
                changed = true
                Log.i(TAG, "default package installed: $packageName")
            } else {
                state.setProperty("$packageName.status", "pending-retry")
                Log.w(TAG, "default package not ready: $packageName; see $logFile")
            }
            writeState(stateFile, state)
        }
        return changed
    }

    private fun runPkg(context: Context, prefix: File, vararg args: String): Boolean {
        val pkg = File(prefix, "bin/pkg")
        if (!pkg.isFile) {
            Log.w(TAG, "pkg wrapper missing: $pkg")
            return false
        }
        val command = ArrayList<String>().apply {
            add(pkg.absolutePath)
            addAll(args)
        }
        val logFile = File(context.filesDir, "env-seed-install.log")
        var process: Process? = null
        return try {
            val home = File(context.filesDir, "home").apply { mkdirs() }
            val tmp = File(prefix, "tmp").apply { mkdirs() }
            logFile.parentFile?.mkdirs()
            val builder = ProcessBuilder(command).apply {
                directory(context.filesDir)
                redirectErrorStream(true)
                redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                environment().apply {
                    put("PREFIX", prefix.absolutePath)
                    put("HOME", home.absolutePath)
                    put("TMPDIR", tmp.absolutePath)
                    put("PATH", "${File(prefix, "bin").absolutePath}:/system/bin")
                    put("LD_LIBRARY_PATH", File(prefix, "lib").absolutePath)
                    val preload = File(prefix, "lib/libtermux-exec.so")
                    if (preload.isFile) put("LD_PRELOAD", preload.absolutePath)
                    put("SSL_CERT_FILE", File(prefix, "etc/tls/cert.pem").absolutePath)
                    put("CURL_CA_BUNDLE", File(prefix, "etc/tls/cert.pem").absolutePath)
                    put("OPENSSL_CONF", File(prefix, "etc/tls/openssl.cnf").absolutePath)
                    put("GIT_SSL_CAINFO", File(prefix, "etc/tls/cert.pem").absolutePath)
                    put("AGY_APPLICATION_ID", context.packageName)
                    put("LANG", "C.UTF-8")
                }
            }
            process = builder.start()
            if (!process.waitFor(COMMAND_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                appendLog(logFile, "\n[AGY] timed out running: $command\n")
                return false
            }
            val result = process.exitValue()
            if (result != 0) appendLog(logFile, "\n[AGY] exit=$result command=$command\n")
            result == 0
        } catch (e: Exception) {
            process?.destroyForcibly()
            appendLog(logFile, "\n[AGY] failed command=$command error=$e\n")
            Log.w(TAG, "cannot run pkg $command: ${e.message}")
            false
        }
    }

    private fun isPackageAvailable(
        context: Context,
        prefix: File,
        packageName: String,
        logFile: File,
    ): Boolean {
        val executable = when (packageName) {
            "python" -> "python3"
            "nodejs", "nodejs-lts" -> "node"
            else -> packageName
        }
        val binary = File(prefix, "bin/$executable")
        if (!binary.isFile) return false
        var process: Process? = null
        return try {
            val builder = ProcessBuilder(binary.absolutePath, "--version").apply {
                directory(context.filesDir)
                redirectErrorStream(true)
                redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                environment().apply {
                    put("PREFIX", prefix.absolutePath)
                    put("HOME", File(context.filesDir, "home").absolutePath)
                    put("PATH", "${File(prefix, "bin").absolutePath}:/system/bin")
                    put("LD_LIBRARY_PATH", File(prefix, "lib").absolutePath)
                    val preload = File(prefix, "lib/libtermux-exec.so")
                    if (preload.isFile) put("LD_PRELOAD", preload.absolutePath)
                }
            }
            process = builder.start()
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return false
            }
            process.exitValue() == 0
        } catch (_: Exception) {
            process?.destroyForcibly()
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun hasNetwork(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val info = manager.activeNetworkInfo
            info != null && info.isConnected
        } catch (e: Exception) {
            Log.w(TAG, "cannot check network state: ${e.message}")
            false
        }
    }

    private fun readState(file: File): Properties {
        val properties = Properties()
        if (!file.isFile) return properties
        try {
            FileInputStream(file).use { properties.load(it) }
        } catch (e: IOException) {
            Log.w(TAG, "cannot read seed state: ${e.message}")
        }
        return properties
    }

    private fun writeState(file: File, properties: Properties) {
        val content = buildString {
            for (name in properties.stringPropertyNames()) {
                append(name).append('=').append(properties.getProperty(name)).append('\n')
            }
        }
        AtomicFileWriter.writeText(file, content)
    }

    private fun parseLong(value: String?): Long = try {
        value?.toLong() ?: 0L
    } catch (_: NumberFormatException) {
        0L
    }

    private fun appendLog(file: File, message: String) {
        try {
            FileOutputStream(file, true).use { it.write(message.toByteArray(StandardCharsets.UTF_8)) }
        } catch (_: IOException) {
        }
    }
}
