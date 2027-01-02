package com.agy.shell

import android.content.Context
import android.util.Log
import com.agy.util.ShellQuote
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Dynamic native root (`su`) bridge supporting KernelSU / bakaSU / KernelSU-Next /
 * SukiSU, Magisk, APatch, and generic `su` implementations.
 */
class RootBridge(context: Context) {
    class ExecResult(
        @JvmField val exitCode: Int,
        stdout: String?,
        stderr: String?,
        @JvmField val timedOut: Boolean,
        @JvmField val rootInfo: RootManagerInfo?,
    ) {
        @JvmField val stdout: String = stdout ?: ""
        @JvmField val stderr: String = stderr ?: ""

        val isSuccess: Boolean
            get() = !timedOut && exitCode == 0
    }

    fun interface ProbeCallback {
        fun onProbeComplete(info: RootManagerInfo)
    }

    private val appContext: Context = context.applicationContext

    @Volatile
    private var cachedInfo: RootManagerInfo? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    fun isAvailable(): Boolean = probe(false).granted

    fun probe(): RootManagerInfo = probe(false)

    @Synchronized
    fun probe(forceRefresh: Boolean): RootManagerInfo {
        val now = System.currentTimeMillis()
        val cached = cachedInfo
        if (!forceRefresh && cached != null && (now - cachedAtMs) < PROBE_CACHE_TTL_MS) {
            return cached
        }
        val info = runLiveProbe()
        cachedInfo = info
        cachedAtMs = System.currentTimeMillis()
        return info
    }

    @JvmOverloads
    fun probeAsync(forceRefresh: Boolean, callback: ProbeCallback? = null) {
        Thread({
            val info = try {
                probe(forceRefresh)
            } catch (_: Throwable) {
                null
            }
            if (callback != null && info != null) {
                try {
                    callback.onProbeComplete(info)
                } catch (_: Throwable) {
                }
            }
        }, "RootBridgeProbe").apply {
            isDaemon = true
            start()
        }
    }

    fun getCachedOrFastInfo(): RootManagerInfo {
        cachedInfo?.let { return it }
        probeAsync(false)
        return RootManagerInfo(false, "", "", "none", "", "", false, buildGuidance("none"))
    }

    fun getCachedOrProbe(): RootManagerInfo = cachedInfo ?: probe(false)

    fun exec(cmd: String?, mountMaster: Boolean, timeoutMs: Long, cwd: File?): ExecResult {
        if (cmd == null || cmd.trim().isEmpty()) {
            return ExecResult(1, "", "empty command", false, probe(false))
        }
        var info = probe(false)
        if (!info.granted) info = probe(true)
        if (!info.granted) return ExecResult(126, "", info.guidance, false, info)

        val suBin = info.suPath.ifEmpty { "/system/bin/su" }
        val argv = ArrayList<String>().apply {
            add(suBin)
            if (mountMaster && info.mountMasterSupported) add("-mm")
            add("-c")
            add(buildRootShellPayload(cmd, cwd))
        }
        val pb = ProcessBuilder(argv)
        prepareCleanSuEnvironment(pb)
        pb.directory(if (cwd != null && cwd.isDirectory) cwd else appContext.filesDir)
        return runProcess(pb, if (timeoutMs > 0) timeoutMs else 30000L, info)
    }

    private fun runLiveProbe(): RootManagerInfo {
        var detectedPkg = ""
        var hintedManager = "none"

        val ksuPkg = findInstalledPackage(KERNELSU_PACKAGES)
        val apatchPkg = findInstalledPackage(APATCH_PACKAGES)
        val magiskPkg = findInstalledPackage(MAGISK_PACKAGES)

        when {
            ksuPkg != null -> {
                detectedPkg = ksuPkg
                hintedManager = if (ksuPkg.lowercase(Locale.US).contains("baka")) "bakasu" else "kernelsu"
            }
            apatchPkg != null -> {
                detectedPkg = apatchPkg
                hintedManager = "apatch"
            }
            magiskPkg != null -> {
                detectedPkg = magiskPkg
                hintedManager = "magisk"
            }
        }

        for (candidate in buildOrderedCandidates()) {
            val idPb = ProcessBuilder(candidate, "-c", "id")
            prepareCleanSuEnvironment(idPb)
            val idRes = runProcess(idPb, PROBE_TIMEOUT_MS, null)
            val idOut = "${idRes.stdout} ${idRes.stderr}".trim()
            if (idRes.isSuccess && idOut.contains("uid=0")) {
                val version = probeSuVersion(candidate)
                val mmSupported = probeMountMaster(candidate)
                val selinux = extractSelinuxContext(idOut)
                val resolvedManager = classifyManager(version, selinux, hintedManager)
                return RootManagerInfo(true, candidate, version, resolvedManager, detectedPkg, selinux, mmSupported, "")
            }
        }

        return RootManagerInfo(false, "", "", hintedManager, detectedPkg, "", false, buildGuidance(hintedManager))
    }

    private fun buildOrderedCandidates(): List<String> {
        val ordered = ArrayList<String>()
        for (c in SU_CANDIDATES) {
            if (c != "su") {
                val f = File(c)
                if (f.exists() && f.canExecute()) ordered.add(c)
            }
        }
        if ("/system/bin/su" !in ordered) ordered.add("/system/bin/su")
        if ("su" !in ordered) ordered.add("su")
        return ordered
    }

    private fun probeSuVersion(suBin: String): String {
        val pb = ProcessBuilder(suBin, "-v")
        prepareCleanSuEnvironment(pb)
        val res = runProcess(pb, PROBE_TIMEOUT_MS, null)
        val out = res.stdout.trim().ifEmpty { res.stderr.trim() }
        val nl = out.indexOf('\n')
        return if (nl >= 0) out.substring(0, nl).trim() else out
    }

    private fun probeMountMaster(suBin: String): Boolean {
        val pb = ProcessBuilder(suBin, "-mm", "-c", "id")
        prepareCleanSuEnvironment(pb)
        val res = runProcess(pb, PROBE_TIMEOUT_MS, null)
        return res.isSuccess && res.stdout.contains("uid=0")
    }

    private fun buildRootShellPayload(cmd: String, cwd: File?): String {
        val home = appContext.filesDir.absolutePath
        val prefix = "$home/usr"
        val runtimeBin = "$home/runtime/bin"
        val tmpDir = appContext.cacheDir.absolutePath
        val certPem = "$prefix/etc/tls/cert.pem"
        val opensslConf = "$prefix/etc/tls/openssl.cnf"
        val terminfo = "$prefix/share/terminfo"
        val path = "$runtimeBin:$prefix/bin:$CLEAN_SYSTEM_PATH"

        return buildString {
            append("unset LD_PRELOAD LD_LIBRARY_PATH; ")
            append("export HOME=").append(ShellQuote.quote(home)).append("; ")
            append("export PREFIX=").append(ShellQuote.quote(prefix)).append("; ")
            append("export TMPDIR=").append(ShellQuote.quote(tmpDir)).append("; ")
            append("export PATH=").append(ShellQuote.quote(path)).append("; ")
            append("export SSL_CERT_FILE=").append(ShellQuote.quote(certPem)).append("; ")
            append("export CURL_CA_BUNDLE=").append(ShellQuote.quote(certPem)).append("; ")
            append("export GIT_SSL_CAINFO=").append(ShellQuote.quote(certPem)).append("; ")
            append("export OPENSSL_CONF=").append(ShellQuote.quote(opensslConf)).append("; ")
            append("export GIT_CONFIG_NOSYSTEM=1; ")
            append("export GIT_ATTR_NOSYSTEM=1; ")
            append("export TERM=xterm-256color; ")
            append("export TERMINFO=").append(ShellQuote.quote(terminfo)).append("; ")
            if (cwd != null && cwd.isDirectory) {
                append("cd ").append(ShellQuote.quote(cwd.absolutePath)).append(" 2>/dev/null || true; ")
            }
            append(cmd)
        }
    }

    private fun prepareCleanSuEnvironment(pb: ProcessBuilder) {
        pb.environment().apply {
            remove("LD_LIBRARY_PATH")
            remove("LD_PRELOAD")
            put("PATH", CLEAN_SYSTEM_PATH)
        }
    }

    private fun classifyManager(version: String, selinux: String, hintedManager: String): String {
        val combined = "$version $selinux".lowercase(Locale.US)
        return when {
            combined.contains("bakasu") -> "bakasu"
            combined.contains("kernelsu") || combined.contains("u:r:ksu") ->
                if (hintedManager == "bakasu") "bakasu" else "kernelsu"
            combined.contains("apatch") -> "apatch"
            combined.contains("magisk") -> "magisk"
            hintedManager != "none" -> hintedManager
            else -> "su"
        }
    }

    private fun buildGuidance(hintedManager: String): String {
        val pkg = appContext.packageName
        return when (hintedManager) {
            "bakasu", "kernelsu" ->
                "Root access is not granted yet. Open your KernelSU / bakaSU Manager, grant " +
                    "Superuser access to Antigravity ($pkg), then fully restart Antigravity."
            "apatch" ->
                "Root access is not granted yet. Open APatch Manager, grant Superuser access to " +
                    "Antigravity ($pkg), then restart Antigravity."
            "magisk" ->
                "Root access is not granted yet. Allow the Superuser prompt in Magisk Manager for " +
                    "Antigravity ($pkg) and retry."
            else ->
                "Root access (su) is not granted to Antigravity ($pkg). " +
                    "Grant Superuser in KernelSU / bakaSU / Magisk / APatch (or allow in Sui) and restart."
        }
    }

    private fun findInstalledPackage(candidates: Array<String>): String? {
        val pm = appContext.packageManager ?: return null
        for (pkg in candidates) {
            try {
                pm.getPackageInfo(pkg, 0)
                return pkg
            } catch (_: Throwable) {
            }
        }
        return null
    }

    companion object {
        private const val TAG = "RootBridge"
        private const val PROBE_TIMEOUT_MS = 3000L
        private const val PROBE_CACHE_TTL_MS = 15000L
        private const val CLEAN_SYSTEM_PATH =
            "/system/bin:/sbin:/vendor/bin:/system/xbin:/debug_ramdisk:/su/bin"

        private val SU_CANDIDATES = arrayOf(
            "/system/bin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/system/xbin/su",
            "/vendor/bin/su",
            "/su/bin/su",
            "su",
        )
        private val KERNELSU_PACKAGES = arrayOf(
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
            "com.shirkneko.sukisu",
            "com.sukisu.ultra",
            "com.bakasu.manager",
            "me.bakasu.manager",
            "org.bakasu.manager",
        )
        private val APATCH_PACKAGES = arrayOf("me.bmax.apatch")
        private val MAGISK_PACKAGES = arrayOf("com.topjohnwu.magisk")

        @Volatile
        private var sharedInstance: RootBridge? = null

        @JvmStatic
        fun getShared(context: Context): RootBridge {
            return sharedInstance ?: synchronized(RootBridge::class.java) {
                sharedInstance ?: RootBridge(context).also { sharedInstance = it }
            }
        }

        private fun extractSelinuxContext(idOutput: String): String {
            val idx = idOutput.indexOf("context=")
            if (idx < 0) return ""
            var tail = idOutput.substring(idx + "context=".length).trim()
            val space = tail.indexOf(' ')
            if (space >= 0) tail = tail.substring(0, space)
            val nl = tail.indexOf('\n')
            return if (nl >= 0) tail.substring(0, nl).trim() else tail.trim()
        }

        private fun runProcess(pb: ProcessBuilder, timeoutMs: Long, info: RootManagerInfo?): ExecResult {
            var proc: Process? = null
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            return try {
                proc = pb.start()
                val outStream = proc.inputStream
                val errStream = proc.errorStream
                val outThread = Thread({ drainStream(outStream, outBuf) }, "RootStdout").apply { start() }
                val errThread = Thread({ drainStream(errStream, errBuf) }, "RootStderr").apply { start() }
                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (finished) {
                    val code = proc.exitValue()
                    outThread.join(500)
                    errThread.join(500)
                    ExecResult(code, outBuf.toString().trim(), errBuf.toString().trim(), false, info)
                } else {
                    proc.destroy()
                    errBuf.append("\n[Root process timed out after ").append(timeoutMs).append("ms]")
                    ExecResult(-1, outBuf.toString().trim(), errBuf.toString().trim(), true, info)
                }
            } catch (e: Exception) {
                Log.d(TAG, "su exec failed: ${e.message}")
                ExecResult(-1, outBuf.toString().trim(), e.message ?: e.javaClass.simpleName, false, info)
            } finally {
                try {
                    proc?.destroy()
                } catch (_: Throwable) {
                }
            }
        }

        private fun drainStream(input: InputStream, out: StringBuilder) {
            try {
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (out.isNotEmpty()) out.append('\n')
                        out.append(line)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}
