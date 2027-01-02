package com.agy.install

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import android.util.Log
import com.agy.util.AssetPicker
import com.agy.util.AtomicFileWriter
import com.agy.util.FileModeUtil
import com.agy.util.PathSafety
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Installs and migrates the mutable Bionic prefix without deleting package/user state. */
object EnvInstaller {
    private const val TAG = "EnvInstaller"
    private const val STATE_SCHEMA = "2"

    @JvmStatic
    fun prefix(context: Context): File = EnvPaths.prefix(context)

    @JvmStatic
    fun is32BitUserspace(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val abis64 = Build.SUPPORTED_64_BIT_ABIS
            if (abis64 == null || abis64.isEmpty()) return true
        }
        return !File("/system/bin/linker64").exists()
    }

    @JvmStatic
    fun isInstalled(context: Context): Boolean {
        val prefix = prefix(context)
        val basic = File(prefix, EnvPaths.MARKER).isFile && File(prefix, EnvPaths.BASH_REL).isFile
        if (!basic) return false
        if (is32BitUserspace() && !bashSmokeTest(context, prefix)) {
            Log.w(TAG, "installed prefix bash failed smoke test on 32-bit userspace; forcing reinstall with ARM bootstrap")
            return false
        }
        return true
    }

    @JvmStatic
    @Synchronized
    fun install(context: Context?): Boolean {
        requireNotNull(context) { "null context" }
        val ctx = context.applicationContext ?: context
        val assets = ctx.assets
        val prefix = prefix(ctx)
        validatePrefixLocation(ctx, prefix)

        val manifest = EnvBundleManifest.load(assets)
        var bootstrapAsset: String? = null
        if (is32BitUserspace()) {
            bootstrapAsset = AssetPicker.pick(assets, EnvPaths.ASSET_BOOTSTRAP_ARM)
            if (bootstrapAsset != null) {
                Log.i(TAG, "32-bit Android userspace detected without linker64; using 32-bit ARM bootstrap: $bootstrapAsset")
            }
        }
        if (bootstrapAsset == null) {
            bootstrapAsset = AssetPicker.pick(assets, EnvPaths.ASSET_BOOTSTRAP, EnvPaths.ASSET_BOOTSTRAP_PLAIN)
        }
        if (bootstrapAsset == null) {
            throw IllegalStateException("required asset missing: ${EnvPaths.ASSET_BOOTSTRAP}")
        }
        if (isInstalled(ctx)) {
            updateManagedLayers(ctx, assets, prefix, manifest)
            return false
        }
        installFresh(ctx, assets, prefix, bootstrapAsset, manifest)
        return true
    }

    private fun validatePrefixLocation(context: Context, prefix: File) {
        try {
            val filesDir = context.filesDir
            val userData = File(filesDir, EnvPaths.USER_DATA_DIR)
            if (!PathSafety.isInside(filesDir, prefix) ||
                PathSafety.isInside(userData, prefix) ||
                PathSafety.isInside(prefix, userData)
            ) {
                throw IllegalStateException("refusing unsafe env prefix location: $prefix")
            }
        } catch (e: IOException) {
            throw IllegalStateException("cannot resolve prefix $prefix", e)
        }
    }

    private fun installFresh(
        context: Context,
        assets: AssetManager,
        prefix: File,
        bootstrapAsset: String,
        manifest: EnvBundleManifest,
    ) {
        val parent = prefix.parentFile
        if (parent == null || (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory)) {
            throw IllegalStateException("cannot create prefix parent: $parent")
        }
        val stage = File(parent, ".usr-stage-${UUID.randomUUID()}")
        var quarantined: File? = null
        try {
            if (!stage.mkdirs() && !stage.isDirectory) {
                throw IOException("cannot create staging prefix: $stage")
            }
            val targetPrefix = prefix.absolutePath
            val isArm = bootstrapAsset == EnvPaths.ASSET_BOOTSTRAP_ARM
            val expectedSha = if (isArm && manifest.bootstrapArmSha256 != null) {
                manifest.bootstrapArmSha256
            } else {
                manifest.bootstrapSha256
            }
            val expectedSymlinks = if (isArm && manifest.bootstrapArmSymlinkCount > 0) {
                manifest.bootstrapArmSymlinkCount
            } else {
                manifest.bootstrapSymlinkCount
            }
            BootstrapExtractor.extract(assets, bootstrapAsset, stage, expectedSha, expectedSymlinks)
            OverlayCopier.overlay(assets, EnvPaths.ASSET_OVERLAY, stage)
            PkgInstaller.install(assets, stage, targetPrefix)
            prepareTree(stage, targetPrefix)
            writeMarker(stage, manifest, expectedSha, expectedSha, false, targetPrefix)
            validateTree(stage, expectedSymlinks)

            if (prefix.exists() || TextFileDetector.isSymlink(prefix)) {
                val q = File(parent, ".usr-incomplete-${UUID.randomUUID()}")
                if (!prefix.renameTo(q)) {
                    throw IOException("cannot preserve incomplete prefix $prefix")
                }
                quarantined = q
            }
            if (!stage.renameTo(prefix)) {
                restoreQuarantine(prefix, quarantined)
                throw IOException("cannot atomically publish staging prefix $stage")
            }
            if (!bashSmokeTest(context, prefix)) {
                val failed = File(parent, ".usr-failed-${UUID.randomUUID()}")
                if (!prefix.renameTo(failed)) {
                    Log.e(TAG, "new prefix failed smoke test and could not be quarantined: $prefix")
                }
                restoreQuarantine(prefix, quarantined)
                throw IOException("installed bash failed its smoke test; prefix preserved for diagnosis")
            }
            Log.i(TAG, "env prefix installed atomically: $prefix bundle=${manifest.bundleId}")
        } catch (e: Exception) {
            deleteTreeQuietly(stage, context.filesDir)
            throw IllegalStateException("env install failed: ${e.message}", e)
        }
    }

    private fun updateManagedLayers(
        context: Context,
        assets: AssetManager,
        prefix: File,
        manifest: EnvBundleManifest,
    ) {
        val previous = readState(File(prefix, EnvPaths.MARKER))
        val oldBootstrap = previous.getProperty("bootstrap_sha256")
        val oldOverlay = previous.getProperty("overlay_sha256")
        val oldPkg = previous.getProperty("pkg_sha256")
        val oldPath = previous.getProperty("prefix_path")
        val targetPrefix = prefix.absolutePath

        val bootstrapKnown = oldBootstrap != null && oldBootstrap != "legacy"
        val bootstrapMatches = manifest.bootstrapSha256 == oldBootstrap
        val bootstrapPending = !bootstrapMatches
        val appliedBootstrap = if (bootstrapKnown) oldBootstrap!! else "legacy"
        if (bootstrapKnown && bootstrapPending) {
            Log.w(
                TAG,
                "bootstrap changed; preserving mutable prefix until an explicit migration is available " +
                    "(installed=$oldBootstrap, bundled=${manifest.bootstrapSha256})",
            )
        } else if (!bootstrapKnown && bootstrapPending) {
            Log.w(
                TAG,
                "legacy prefix has no base version; preserving it and refreshing only AGY-managed overlay/pkg layers",
            )
        }

        val overlayChanged = manifest.overlaySha256 != oldOverlay
        val pkgChanged = manifest.pkgSha256 != oldPkg
        if (overlayChanged) OverlayCopier.overlay(assets, EnvPaths.ASSET_OVERLAY, prefix)
        if (pkgChanged) PkgInstaller.install(assets, prefix, targetPrefix)

        val prefixMoved = targetPrefix != oldPath
        if (prefixMoved || overlayChanged || pkgChanged) {
            TermuxSymlinkFixer.fix(prefix, targetPrefix)
            TermuxShebangRewriter.rewrite(prefix, targetPrefix)
            TermuxPrefixRewriter.rewrite(prefix, targetPrefix)
        }
        if (overlayChanged || pkgChanged) FileModeUtil.recursiveSetExec(File(prefix, "bin"))
        FileModeUtil.setExec(File(prefix, "libexec/pkg/pkg"))
        val fixPaths = File(prefix, EnvPaths.FIX_PATHS_REL)
        if (fixPaths.isFile) FileModeUtil.setExec(fixPaths)
        TermuxHooksRemover.remove(prefix)
        validateTree(prefix, 0)
        writeMarker(prefix, manifest, appliedBootstrap, manifest.bootstrapSha256, bootstrapPending, targetPrefix)
        Log.i(
            TAG,
            "env managed layers ready: overlay=${if (overlayChanged) "updated" else "current"} " +
                "pkg=${if (pkgChanged) "updated" else "current"} " +
                "bootstrap=${if (bootstrapPending) "pending" else "current"}",
        )
    }

    private fun prepareTree(root: File, targetPrefix: String) {
        TermuxSymlinkFixer.fix(root, targetPrefix)
        TermuxShebangRewriter.rewrite(root, targetPrefix)
        TermuxPrefixRewriter.rewrite(root, targetPrefix)
        FileModeUtil.recursiveSetExec(File(root, "bin"))
        FileModeUtil.setExec(File(root, "libexec/pkg/pkg"))
        val fixPaths = File(root, EnvPaths.FIX_PATHS_REL)
        if (fixPaths.isFile) FileModeUtil.setExec(fixPaths)
        TermuxHooksRemover.remove(root)
    }

    private fun validateTree(prefix: File, minimumSymlinks: Int) {
        val bin = File(prefix, "bin")
        requireFile(File(bin, "bash"), "bash")
        requireFile(File(bin, "sh"), "sh")
        requireFile(File(bin, "pkg"), "pkg wrapper")
        requireFile(File(prefix, "lib/libtermux-exec.so"), "libtermux-exec.so")
        if (minimumSymlinks > 0) {
            val actual = countSymlinks(prefix)
            if (actual < minimumSymlinks) {
                throw IllegalStateException("bootstrap symlink set incomplete: $actual < $minimumSymlinks")
            }
        }
    }

    private fun requireFile(file: File, name: String) {
        if (!file.isFile) throw IllegalStateException("required env file missing: $name at $file")
    }

    private fun countSymlinks(dir: File): Int {
        val children = dir.listFiles() ?: return 0
        var count = 0
        for (child in children) {
            if (TextFileDetector.isSymlink(child)) count++
            else if (child.isDirectory) count += countSymlinks(child)
        }
        return count
    }

    private fun readState(marker: File): Properties {
        val state = Properties()
        if (!marker.isFile) return state
        try {
            FileInputStream(marker).use { state.load(it) }
        } catch (e: Exception) {
            Log.w(TAG, "cannot read env state $marker: ${e.message}")
        }
        return state
    }

    private fun writeMarker(
        prefix: File,
        manifest: EnvBundleManifest,
        appliedBootstrap: String,
        targetBootstrap: String,
        pending: Boolean,
        targetPrefix: String,
    ) {
        val content = "schema=$STATE_SCHEMA\n" +
            "bundle_id=${manifest.bundleId}\n" +
            "bootstrap_sha256=$appliedBootstrap\n" +
            "bootstrap_target_sha256=$targetBootstrap\n" +
            "bootstrap_update_pending=$pending\n" +
            "overlay_sha256=${manifest.overlaySha256}\n" +
            "pkg_sha256=${manifest.pkgSha256}\n" +
            "prefix_path=$targetPrefix\n"
        val marker = File(prefix, EnvPaths.MARKER)
        AtomicFileWriter.writeText(marker, content)
        val written = readState(marker)
        if (manifest.bundleId != written.getProperty("bundle_id")) {
            throw IllegalStateException("cannot persist env state marker: $marker")
        }
    }

    private fun bashSmokeTest(context: Context, prefix: File): Boolean {
        var process: Process? = null
        return try {
            val builder = ProcessBuilder(File(prefix, "bin/bash").absolutePath, "-c", "exit 0").apply {
                directory(context.filesDir)
                redirectErrorStream(true)
                environment().apply {
                    put("PREFIX", prefix.absolutePath)
                    put("HOME", File(prefix.parentFile, "home").absolutePath)
                    put("TMPDIR", File(prefix, "tmp").absolutePath)
                    put("PATH", "${File(prefix, "bin").absolutePath}:/system/bin")
                    put("LD_LIBRARY_PATH", File(prefix, "lib").absolutePath)
                    val preload = File(prefix, "lib/libtermux-exec.so")
                    if (preload.isFile) put("LD_PRELOAD", preload.absolutePath)
                    put("AGY_APPLICATION_ID", context.packageName)
                }
            }
            process = builder.start()
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return false
            }
            process.exitValue() == 0
        } catch (e: Exception) {
            process?.destroyForcibly()
            Log.w(TAG, "bash smoke test failed: ${e.message}")
            false
        }
    }

    private fun restoreQuarantine(prefix: File, quarantined: File?) {
        if (quarantined != null && quarantined.exists() && !prefix.exists() && !quarantined.renameTo(prefix)) {
            Log.e(TAG, "cannot restore preserved prefix $quarantined -> $prefix")
        }
    }

    private fun deleteTreeQuietly(root: File?, filesDir: File) {
        root ?: return
        if (!root.exists() || TextFileDetector.isSymlink(root)) {
            if (TextFileDetector.isSymlink(root)) root.delete()
            return
        }
        try {
            if (!PathSafety.isInside(filesDir, root) || root == filesDir) {
                Log.e(TAG, "refusing to clean unsafe staging path: $root")
                return
            }
            root.listFiles()?.forEach { deleteTreeQuietly(it, filesDir) }
            if (!root.delete()) Log.w(TAG, "cannot remove failed staging path: $root")
        } catch (e: IOException) {
            Log.w(TAG, "cannot validate failed staging path: ${e.message}")
        }
    }
}
