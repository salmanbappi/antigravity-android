package com.agy.install

import android.content.res.AssetManager
import android.util.Log
import com.agy.util.AssetUnpacker
import com.agy.util.IoUtil
import com.agy.util.Sha256
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Stages and extracts the pinned bootstrap; fallback extraction must preserve its symlinks. */
object BootstrapExtractor {
    private const val TAG = "BootstrapExtractor"

    @JvmStatic
    @JvmOverloads
    fun extract(
        assets: AssetManager,
        asset: String,
        prefix: File,
        expectedSha256: String? = null,
        expectedSymlinkCount: Int = 0,
    ) {
        var tmp: File? = null
        try {
            tmp = File.createTempFile("bootstrap", ".tar", prefix)
            AssetUnpacker.copyFile(assets, asset, tmp)
            if (expectedSha256 != null) {
                val actual = Sha256.of(tmp)
                if (expectedSha256 != actual) {
                    throw IOException("bootstrap sha256 mismatch: got $actual want $expectedSha256")
                }
            }
        } catch (e: Exception) {
            IoUtil.deleteQuietly(tmp)
            throw IllegalStateException("cannot stage/verify $asset: ${e.message}", e)
        }

        val staged = tmp!!
        val gzip = isGzip(staged)
        Log.i(TAG, "bootstrap $asset format=${if (gzip) "gzip" else "plain-tar"}")

        try {
            if (TarRunner.runToyboxTar(staged, prefix, gzip) &&
                File(prefix, "bin").isDirectory &&
                countSymlinks(prefix) >= expectedSymlinkCount
            ) {
                verifyRequiredFiles(prefix, expectedSymlinkCount)
                Log.i(TAG, "bootstrap extracted with system tar")
                return
            }
            Log.w(TAG, "system tar unavailable/incomplete; using path-safe Java fallback")
            val extractedLinks = FileInputStream(staged).use { input ->
                if (gzip) TarExtractor.untarGz(input, prefix) else TarExtractor.untar(input, prefix)
            }
            if (extractedLinks < expectedSymlinkCount) {
                throw IOException("bootstrap symlink count mismatch: extracted $extractedLinks expected at least $expectedSymlinkCount")
            }
            verifyRequiredFiles(prefix, expectedSymlinkCount)
            Log.i(TAG, "bootstrap extracted with Java fallback; symlinks=$extractedLinks")
        } catch (e: IOException) {
            throw IllegalStateException("bootstrap extraction failed: ${e.message}", e)
        } finally {
            IoUtil.deleteQuietly(staged)
        }
    }

    @Throws(IOException::class)
    private fun verifyRequiredFiles(prefix: File, expectedSymlinkCount: Int) {
        val bin = File(prefix, "bin")
        val bash = File(bin, "bash")
        val sh = File(bin, "sh")
        if (!bin.isDirectory || !bash.isFile || !sh.isFile) {
            throw IOException("bootstrap is missing required shell files under $bin")
        }
        if (expectedSymlinkCount > 0 && !TextFileDetector.isSymlink(sh)) {
            throw IOException("bootstrap bin/sh symlink was not preserved")
        }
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

    private fun isGzip(file: File?): Boolean {
        if (file == null || !file.isFile || file.length() < 2L) return false
        return try {
            FileInputStream(file).use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x1f && b1 == 0x8b
            }
        } catch (e: IOException) {
            Log.w(TAG, "cannot read magic of $file: $e")
            false
        }
    }
}
