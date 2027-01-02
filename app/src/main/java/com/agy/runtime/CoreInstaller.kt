package com.agy.runtime

import android.content.Context
import android.util.Log
import com.agy.BuildConfig
import com.agy.install.EnvInstaller
import com.agy.install.EnvPaths
import com.agy.install.TermuxPrefixRewriter
import com.agy.util.AssetUnpacker
import com.agy.util.AtomicFileWriter
import com.agy.util.FileModeUtil
import com.agy.util.IoUtil
import com.agy.util.Sha256
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Phase 1: extract + verify the core runtime and the web UI (fail-closed). */
object CoreInstaller {
    private const val TAG = "CoreInstaller"

    @JvmStatic
    fun installCore(rm: RuntimeManager) {
        val ctx = rm.appContext()
        val runtimeDir = rm.getRuntimeDir()
        val manifestHash = getAssetManifestHash(ctx)
        val expectedHash = "$manifestHash:${getApkVersionToken(ctx)}"
        val upToDate = isRuntimeUpToDate(rm, expectedHash)

        if (!upToDate) {
            Log.i(TAG, "extracting assets/runtime (first launch or runtime update)")
            try {
                wipe(rm, runtimeDir)
                AssetUnpacker.unpackTree(ctx.assets, RuntimePaths.RUNTIME_ASSET, runtimeDir)
            } catch (e: IOException) {
                throw IllegalStateException("cannot unpack assets/runtime into $runtimeDir: ${e.message}", e)
            }
            FileModeUtil.recursiveSetReadableExecutable(rm.getBinDir())
            FileModeUtil.recursiveSetReadableExecutable(rm.getLibDir())
            val manifestError = ManifestVerifier.verifyError(ctx, runtimeDir)
            if (manifestError != null) {
                throw IllegalStateException("runtime integrity check failed: $manifestError")
            }
            writeMarker(rm.getRuntimeDir(), RuntimePaths.RUNTIME_MARKER, expectedHash)
        } else {
            Log.i(TAG, "runtime up to date (manifest hash matched); skipping extract")
        }

        val webToken = getApkVersionToken(ctx)
        if (!isWebExtracted(rm, webToken)) {
            try {
                AssetUnpacker.unpackTree(ctx.assets, RuntimePaths.WEB_ASSET, rm.getWebDir())
                writeMarker(rm.getWebDir(), RuntimePaths.WEB_MARKER, webToken)
            } catch (e: IOException) {
                throw IllegalStateException("cannot unpack assets/web into ${rm.getWebDir()}: ${e.message}", e)
            }
        }

        rm.writeNetworkConfig()
        rm.startNetworkMonitor()
        OnboardingSeeder.seed(ctx, rm.getAppDataDir(), rm.getProjectsDir())
        syncBuiltinPlugins(rm)
        ShellBridgeInstaller.installFallbackBridges(rm.getBinDir(), ctx)
        ShellBridgeInstaller.installOpenUrlShims(rm.getBinDir(), ctx)

        if (EnvInstaller.isInstalled(ctx)) {
            val prefix = EnvInstaller.prefix(ctx)
            val prefixBash = File(prefix, EnvPaths.BASH_REL)
            if (prefixBash.isFile) {
                TermuxPrefixRewriter.patchBashBinary(prefixBash)
            }
            TermuxPrefixRewriter.patchElfBinaries(prefix, prefix.absolutePath)
            ShellBridgeInstaller.install(rm)
        }
    }

    @JvmStatic
    @Synchronized
    fun syncBuiltinPlugins(rm: RuntimeManager) {
        val ctx = rm.appContext()
        try {
            val pluginAssets = ctx.assets.list("plugins")
            if (pluginAssets == null || pluginAssets.isEmpty()) return
            val builtinPluginsDir = File(rm.getAppDataDir(), "builtin/plugins")
            val configPluginsDir = rm.getConfigPluginsDir()
            val apkVersionToken = getApkVersionToken(ctx)
            val bundledUpToDate = isBundledPluginsUpToDate(configPluginsDir, apkVersionToken)
            var seededAnyBundled = false

            for (name in pluginAssets) {
                val assetPath = "plugins/$name"
                val children = ctx.assets.list(assetPath)
                if (children == null || children.isEmpty()) continue
                if (isBuiltinPluginOverride(name)) {
                    val destPlugin = File(builtinPluginsDir, name)
                    if (!isBuiltinOverrideUpToDate(rm, builtinPluginsDir, name, destPlugin, apkVersionToken)) {
                        AssetUnpacker.copyTree(ctx.assets, assetPath, destPlugin)
                        writeBuiltinOverrideStamp(rm, builtinPluginsDir, name, apkVersionToken)
                        Log.i(TAG, "synced builtin plugin override into $destPlugin")
                    }
                } else {
                    deleteStaleBuiltinPluginDir(builtinPluginsDir, File(builtinPluginsDir, name))
                    if (!bundledUpToDate) {
                        AssetUnpacker.copyTree(ctx.assets, assetPath, File(configPluginsDir, name))
                        seededAnyBundled = true
                        Log.i(TAG, "seeded bundled local plugin into ${File(configPluginsDir, name)}")
                    }
                }
            }
            if (!bundledUpToDate && seededAnyBundled) {
                writeMarker(configPluginsDir, RuntimePaths.BUNDLED_PLUGINS_MARKER, apkVersionToken)
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot sync bundled plugins: ${e.message}")
        }
    }

    private fun isBuiltinPluginOverride(pluginName: String): Boolean = pluginName == "swarm"

    private fun isBuiltinOverrideUpToDate(
        rm: RuntimeManager,
        builtinPluginsDir: File,
        pluginName: String,
        destPlugin: File,
        apkVersionToken: String,
    ): Boolean {
        if (!File(destPlugin, "plugin.json").isFile) return false
        val stampFile = File(builtinPluginsDir, ".${pluginName}_synced_version")
        if (!stampFile.isFile) return false
        val expected = builtinOverrideStamp(rm, apkVersionToken)
        return try {
            FileInputStream(stampFile).use { expected == IoUtil.readAll(it, "UTF-8").trim() }
        } catch (_: Exception) {
            false
        }
    }

    private fun writeBuiltinOverrideStamp(
        rm: RuntimeManager,
        builtinPluginsDir: File,
        pluginName: String,
        apkVersionToken: String,
    ) {
        writeMarker(builtinPluginsDir, ".${pluginName}_synced_version", builtinOverrideStamp(rm, apkVersionToken))
    }

    private fun builtinOverrideStamp(rm: RuntimeManager, apkVersionToken: String): String {
        var coreChecksum = "none"
        val checksumFile = File(rm.getAppDataDir(), "builtin/.checksum")
        if (checksumFile.isFile) {
            try {
                FileInputStream(checksumFile).use {
                    val raw = IoUtil.readAll(it, "UTF-8").trim()
                    if (raw.isNotEmpty()) coreChecksum = raw
                }
            } catch (_: Exception) {
            }
        }
        return "$apkVersionToken:$coreChecksum"
    }

    private fun getApkVersionToken(ctx: Context): String {
        val lastUpdate = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        return "${BuildConfig.APP_VERSION_CODE}:$lastUpdate"
    }

    private fun isBundledPluginsUpToDate(configPluginsDir: File, expectedToken: String?): Boolean {
        if (expectedToken.isNullOrEmpty()) return false
        val marker = File(configPluginsDir, RuntimePaths.BUNDLED_PLUGINS_MARKER)
        if (!marker.isFile) return false
        return try {
            FileInputStream(marker).use { expectedToken == IoUtil.readAll(it, "UTF-8").trim() }
        } catch (_: Exception) {
            false
        }
    }

    private fun deleteStaleBuiltinPluginDir(builtinPluginsDir: File, target: File) {
        if (!target.exists()) return
        try {
            val rootPath = builtinPluginsDir.canonicalPath
            val targetPath = target.canonicalPath
            if (!targetPath.startsWith(rootPath + File.separator)) {
                Log.w(TAG, "refusing to delete outside builtin/plugins: $target")
                return
            }
            deleteRecursive(target)
            Log.i(TAG, "removed stale non-builtin plugin copy: $target")
        } catch (e: Exception) {
            Log.w(TAG, "cannot remove stale builtin plugin dir $target: ${e.message}")
        }
    }

    private fun deleteRecursive(file: File) {
        file.listFiles()?.forEach { deleteRecursive(it) }
        if (!file.delete()) {
            Log.w(TAG, "could not delete stale path: $file")
        }
    }

    private fun isRuntimeUpToDate(rm: RuntimeManager, expectedHash: String?): Boolean {
        if (expectedHash.isNullOrEmpty()) return false
        val marker = File(rm.getRuntimeDir(), RuntimePaths.RUNTIME_MARKER)
        val core = File(rm.getBinDir(), RuntimePaths.CORE_NAME)
        val loader = File(rm.getBinDir(), RuntimePaths.LOADER_NAME)
        val lseCompat = File(rm.getLibDir(), "liblse_compat.so")
        if (!marker.isFile || !core.isFile || !loader.isFile || !lseCompat.isFile) return false
        return try {
            FileInputStream(marker).use { expectedHash == IoUtil.readAll(it, "UTF-8").trim() }
        } catch (_: Exception) {
            false
        }
    }

    private fun getAssetManifestHash(ctx: Context): String {
        return try {
            ctx.assets.open(RuntimePaths.MANIFEST_ASSET).use { Sha256.of(it) }
        } catch (e: Exception) {
            Log.w(TAG, "cannot hash asset manifest: ${e.message}")
            ""
        }
    }

    private fun isWebExtracted(rm: RuntimeManager, expectedToken: String?): Boolean {
        val marker = File(rm.getWebDir(), RuntimePaths.WEB_MARKER)
        if (!marker.isFile || !File(rm.getWebDir(), "main.js").isFile) return false
        return try {
            FileInputStream(marker).use {
                val actual = IoUtil.readAll(it, "UTF-8").trim()
                if (!expectedToken.isNullOrEmpty() && expectedToken == actual) {
                    true
                } else {
                    Log.i(TAG, "web extraction token mismatch; refreshing assets/web")
                    false
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun writeMarker(dir: File, name: String, content: String = "1") {
        try {
            AtomicFileWriter.writeText(File(dir, name), "$content\n")
        } catch (e: Exception) {
            Log.w(TAG, "cannot write marker $name: ${e.message}")
        }
    }

    @Throws(IOException::class)
    private fun wipe(rm: RuntimeManager, dir: File) {
        assertSafeToWipe(rm, dir)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { wipe(rm, it) }
        if (!dir.delete()) {
            throw IOException("cannot delete $dir")
        }
    }

    @Throws(IOException::class)
    private fun assertSafeToWipe(rm: RuntimeManager, dir: File) {
        val files = rm.appContext().filesDir
        val filesPath = files.canonicalPath
        val geminiPath = File(files, RuntimePaths.GEMINI_DIR).canonicalPath
        val target = dir.canonicalPath
        if (!target.startsWith(filesPath + File.separator)) {
            throw IOException("refusing to wipe outside filesDir: $dir")
        }
        if (target == geminiPath ||
            target.startsWith(geminiPath + File.separator) ||
            geminiPath.startsWith(target + File.separator)
        ) {
            throw IOException("refusing to wipe user data under .gemini: $dir")
        }
    }
}
