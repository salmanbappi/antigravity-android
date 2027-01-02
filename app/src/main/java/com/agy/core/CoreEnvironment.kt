package com.agy.core

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.agy.install.EnvPaths
import com.agy.runtime.RuntimeManager
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileReader
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Builds the environment for the glibc core child process. */
object CoreEnvironment {
    private const val TAG = "CoreEnvironment"
    private const val SIDECAR_MIN_RAM_BYTES = 5500L * 1024 * 1024

    private class CpuFeatures(
        val hasAes: Boolean,
        val hasPmull: Boolean,
        val hasSha1: Boolean,
        val hasSha2: Boolean,
        val hasAtomics: Boolean,
        val isMt676x: Boolean,
        val is64Bit: Boolean,
    )

    private var sCpuFeatures: CpuFeatures? = null

    @JvmStatic
    fun apply(rm: RuntimeManager, pb: ProcessBuilder) {
        val appCtx = rm.appContext()
        val files = appCtx.filesDir
        val bin = rm.getBinDir()
        val env = pb.environment()

        env["HOME"] = files.absolutePath
        env["TMPDIR"] = appCtx.cacheDir.absolutePath
        Log.i(
            TAG,
            "core env: HOME=${files.absolutePath} appDataDir=${rm.getAppDataDir().absolutePath} " +
                "projectsDir=${rm.getProjectsDir().absolutePath} TMPDIR=${appCtx.cacheDir.absolutePath}",
        )
        val prefix = File(files, EnvPaths.PREFIX_DIR)
        val prefixCert = File(prefix, "etc/tls/cert.pem")
        val certFile = if (prefixCert.isFile) prefixCert else rm.getCertFile()
        applyTlsEnv(env, certFile, appCtx.cacheDir)
        val opensslConf = File(prefix, "etc/tls/openssl.cnf")
        if (opensslConf.isFile) env["OPENSSL_CONF"] = opensslConf.absolutePath
        env["GIT_CONFIG_NOSYSTEM"] = "1"
        env["GIT_ATTR_NOSYSTEM"] = "1"
        val inheritedPath = env["PATH"]

        val prefixBash = File(prefix, EnvPaths.BASH_REL)
        val runtimeBash = File(bin, "bash")
        env["PREFIX"] = prefix.absolutePath
        val prefixBin = File(prefix, "bin")
        var finalPath = "${bin.absolutePath}:${prefixBin.absolutePath}"
        if (!inheritedPath.isNullOrEmpty()) finalPath += ":$inheritedPath"
        env["PATH"] = finalPath
        env["SHELL"] = when {
            runtimeBash.isFile && runtimeBash.canExecute() -> runtimeBash.absolutePath
            prefixBash.isFile && prefixBash.canExecute() -> prefixBash.absolutePath
            else -> "/system/bin/sh"
        }
        env["TERM"] = "xterm-256color"
        val terminfo = File(prefix, "share/terminfo")
        if (terminfo.isDirectory) env["TERMINFO"] = terminfo.absolutePath
        env["LANG"] = "C.UTF-8"
        env["LC_ALL"] = "C.UTF-8"

        val godebugBuilder = StringBuilder()
        val existingGodebug = env["GODEBUG"]
        if (!existingGodebug.isNullOrEmpty()) godebugBuilder.append(existingGodebug).append(',')
        godebugBuilder.append("netdns=go,asyncpreemptoff=1")

        val cpu = getCpuFeatures()
        if (!cpu.is64Bit || cpu.isMt676x) {
            Log.w(TAG, "CPU lacks ARMv8 crypto/atomics extension; disabling Go hardware crypto acceleration")
            godebugBuilder.append(",cpu.all=off,arm64.aes=off,arm64.pmull=off,arm64.sha1=off,arm64.sha2=off,arm64.sha3=off,arm64.sha512=off,arm64.crc32=off,arm64.atomics=off,arm64.cpuid=off")
        } else {
            if (!cpu.hasAes) godebugBuilder.append(",arm64.aes=off")
            if (!cpu.hasPmull) godebugBuilder.append(",arm64.pmull=off")
            if (!cpu.hasSha1) godebugBuilder.append(",arm64.sha1=off")
            if (!cpu.hasSha2) godebugBuilder.append(",arm64.sha2=off")
            if (!cpu.hasAtomics) godebugBuilder.append(",arm64.atomics=off")
        }
        env["GODEBUG"] = godebugBuilder.toString()

        applyGoMemoryTuning(appCtx, env)

        env["ANTIGRAVITY_VSCODE_HOST"] = "1"
        env["BROWSER"] = File(bin, "xdg-open").absolutePath
        env["DISPLAY"] = ":0"
        env["WAYLAND_DISPLAY"] = "wayland-0"
        env["XDG_CURRENT_DESKTOP"] = "X-Generic"
        env["XDG_DATA_DIRS"] = rm.getRuntimeDir().absolutePath
        env["XDG_DATA_HOME"] = File(files, ".local/share").absolutePath
        env["XDG_CONFIG_HOME"] = File(files, ".config").absolutePath
        env.remove("LD_LIBRARY_PATH")
        env.remove("LD_PRELOAD")
    }

    private fun applyGoMemoryTuning(context: Context?, env: MutableMap<String, String>) {
        context ?: return
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val totalMb = mi.totalMem / (1024L * 1024L)
            val (memLimit, gogc) = when {
                totalMb < 3500L -> "448MiB" to "75"
                totalMb < 5500L -> "640MiB" to "85"
                totalMb < 7500L -> "1024MiB" to "65"
                else -> "1536MiB" to "100"
            }
            if ("GOMEMLIMIT" !in env) env["GOMEMLIMIT"] = memLimit
            if ("GOGC" !in env) env["GOGC"] = gogc
            Log.i(TAG, "Go runtime tuning (device RAM=${totalMb}MB): GOMEMLIMIT=${env["GOMEMLIMIT"]} GOGC=${env["GOGC"]}")
        } catch (t: Throwable) {
            Log.w(TAG, "failed to configure Go memory tuning: ${t.message}")
        }
    }

    @JvmStatic
    fun isSidecarsSupported(context: Context?): Boolean {
        if (!hasArmHardwareCrypto()) {
            Log.i(TAG, "sidecars disabled: CPU lacks ARMv8 crypto/atomics or is low-end MT676x SoC")
            return false
        }
        if (context != null) {
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    if (am.isLowRamDevice) {
                        Log.i(TAG, "sidecars disabled: isLowRamDevice is true")
                        return false
                    }
                    val mi = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(mi)
                    if (mi.totalMem < SIDECAR_MIN_RAM_BYTES) {
                        Log.i(TAG, "sidecars disabled: device RAM < 5.5GB (${mi.totalMem / (1024 * 1024)}MB)")
                        return false
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "could not query memory info for sidecars probe: ${t.message}")
                return false
            }
        }
        return true
    }

    @JvmStatic
    @Synchronized
    fun hasArmHardwareCrypto(): Boolean {
        val cpu = getCpuFeatures()
        return cpu.is64Bit && !cpu.isMt676x && cpu.hasAes && cpu.hasPmull && cpu.hasAtomics
    }

    @Synchronized
    private fun getCpuFeatures(): CpuFeatures {
        sCpuFeatures?.let { return it }
        val arch = System.getProperty("os.arch", "").orEmpty().lowercase(Locale.US)
        if (!arch.contains("aarch64") && !arch.contains("arm64") && !arch.contains("arm")) {
            return CpuFeatures(true, true, true, true, true, false, true).also { sCpuFeatures = it }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val abis64 = Build.SUPPORTED_64_BIT_ABIS
            if (abis64 == null || abis64.isEmpty()) {
                Log.i(TAG, "device reports no 64-bit ABIs; disabling hardware acceleration")
                return CpuFeatures(false, false, false, false, false, false, false).also { sCpuFeatures = it }
            }
        }
        val hardware = Build.HARDWARE?.lowercase(Locale.US).orEmpty()
        val board = Build.BOARD?.lowercase(Locale.US).orEmpty()
        if (hardware.startsWith("mt676") || board.startsWith("mt676") ||
            hardware.contains("mt6761") || hardware.contains("mt6762")
        ) {
            Log.i(TAG, "detected MediaTek Helio MT676x SoC (hardware=$hardware, board=$board) without crypto extension")
            return CpuFeatures(false, false, false, false, false, true, true).also { sCpuFeatures = it }
        }
        try {
            BufferedReader(FileReader(File("/proc/cpuinfo"))).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val low = line?.trim()?.lowercase(Locale.US) ?: continue
                    if (low.startsWith("features") || low.startsWith("flags")) {
                        val colon = low.indexOf(':')
                        if (colon >= 0) {
                            val flags = " ${low.substring(colon + 1).trim()} "
                            return CpuFeatures(
                                hasAes = flags.contains(" aes "),
                                hasPmull = flags.contains(" pmull "),
                                hasSha1 = flags.contains(" sha1 "),
                                hasSha2 = flags.contains(" sha2 "),
                                hasAtomics = flags.contains(" atomics "),
                                isMt676x = false,
                                is64Bit = true,
                            ).also { sCpuFeatures = it }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "could not read /proc/cpuinfo for crypto probe: ${t.message}")
        }
        return CpuFeatures(false, false, false, false, false, false, true).also { sCpuFeatures = it }
    }

    @JvmStatic
    fun applyTlsEnv(env: MutableMap<String, String>, baseCert: File, tmpDir: File) {
        val basePath = baseCert.absolutePath
        val combined = File(tmpDir, "agy-ca-bundle.pem")
        var extra = env["NODE_EXTRA_CA_CERTS"]
        if (extra.isNullOrEmpty()) extra = env["REQUESTS_CA_BUNDLE"]
        var chosen = basePath
        if (!extra.isNullOrEmpty() && extra != basePath && extra != combined.absolutePath) {
            val extraFile = File(extra)
            if (extraFile.isFile && extraFile.canRead()) {
                chosen = buildCombinedCaBundle(baseCert, extraFile, combined, tmpDir)
                env["REQUESTS_CA_BUNDLE"] = chosen
                env["PIP_CERT"] = chosen
                env["AWS_CA_BUNDLE"] = chosen
                env["GRPC_DEFAULT_SSL_ROOTS_FILE_PATH"] = chosen
                env["npm_config_cafile"] = chosen
            }
        }
        env["SSL_CERT_FILE"] = chosen
        env["CURL_CA_BUNDLE"] = chosen
        env["GIT_SSL_CAINFO"] = chosen
    }

    private fun buildCombinedCaBundle(
        baseCert: File,
        extraCert: File,
        combined: File,
        tmpDir: File,
    ): String {
        if (!baseCert.isFile || !baseCert.canRead()) return extraCert.absolutePath
        val stampKey = "${baseCert.absolutePath}:${extraCert.absolutePath}"
        val stamp = File(tmpDir, "agy-ca-bundle.src")
        if (combined.isFile && combined.length() > 0L && stampKey == readSmallText(stamp)) {
            return combined.absolutePath
        }
        val tmp = File(tmpDir, "agy-ca-bundle.pem.tmp")
        try {
            if (!tmpDir.exists()) tmpDir.mkdirs()
            FileOutputStream(tmp).use { out ->
                copyFileBytes(baseCert, out)
                out.write('\n'.code)
                copyFileBytes(extraCert, out)
            }
            if (tmp.renameTo(combined)) {
                try {
                    FileOutputStream(stamp).use { it.write(stampKey.toByteArray(StandardCharsets.UTF_8)) }
                } catch (_: IOException) {
                }
                return combined.absolutePath
            }
        } catch (e: IOException) {
            Log.w(TAG, "failed to build combined CA bundle: ${e.message}")
        }
        tmp.delete()
        return extraCert.absolutePath
    }

    @Throws(IOException::class)
    private fun copyFileBytes(src: File, out: FileOutputStream) {
        val buf = ByteArray(8192)
        FileInputStream(src).use { input ->
            var n: Int
            while (input.read(buf).also { n = it } > 0) {
                out.write(buf, 0, n)
            }
        }
    }

    private fun readSmallText(file: File): String? {
        if (!file.isFile || file.length() > 4096L) return null
        return try {
            FileInputStream(file).use { input ->
                val data = ByteArray(file.length().toInt())
                var read = 0
                while (read < data.size) {
                    val n = input.read(data, read, data.size - read)
                    if (n < 0) break
                    read += n
                }
                String(data, 0, read, StandardCharsets.UTF_8)
            }
        } catch (_: IOException) {
            null
        }
    }
}
