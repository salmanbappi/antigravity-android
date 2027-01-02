package com.agy.install

import android.util.Log
import com.agy.BuildConfig
import com.agy.util.AtomicFileWriter
import com.agy.util.IoUtil
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher

/**
 * Full rewrite pass: replaces every Android app-private prefix
 * (`/data/data/com.<anyid>/files/usr`) with our prefix in text files and ELF binaries.
 */
object TermuxPrefixRewriter {
    private const val TAG = "TermuxPrefixRewriter"

    @JvmStatic
    @JvmOverloads
    fun rewrite(root: File, targetPrefix: String = root.absolutePath) {
        patchBashBinary(File(root, EnvPaths.BASH_REL))
        patchElfBinaries(root, targetPrefix)
        var rewritten = 0
        for (dir in EnvPaths.SCRIPT_DIRS) {
            rewritten += rewriteIn(File(root, dir), targetPrefix)
        }
        if (rewritten > 0) Log.i(TAG, "rewrote termux paths in $rewritten file(s) -> $targetPrefix")
    }

    @JvmStatic
    fun patchBashBinary(bashFile: File?) {
        if (bashFile == null || !bashFile.isFile) return
        val marker = resolveBashPatchMarker(bashFile)
        val currentStamp = "${bashFile.length()}:${bashFile.lastModified()}"
        if (marker != null && marker.isFile) {
            try {
                val existing = FileInputStream(marker).use { IoUtil.readAll(it, "UTF-8").trim() }
                if (currentStamp == existing) return
            } catch (_: Exception) {
            }
        }
        try {
            val full = FileInputStream(bashFile).use { IoUtil.readAllBytes(it) }
            val t1 = "/data/data/com.termux/files/usr/etc/profile\u0000".toByteArray(StandardCharsets.ISO_8859_1)
            val r1 = ByteArray(t1.size)
            val p1 = "/etc/profile\u0000".toByteArray(StandardCharsets.ISO_8859_1)
            System.arraycopy(p1, 0, r1, 0, p1.size)

            val t2 = "/data/data/com.termux/files/usr/etc/bash.bashrc\u0000".toByteArray(StandardCharsets.ISO_8859_1)
            val r2 = ByteArray(t2.size)
            val p2 = "/etc/bash.bashrc\u0000".toByteArray(StandardCharsets.ISO_8859_1)
            System.arraycopy(p2, 0, r2, 0, p2.size)

            var modified = false
            val idx1 = indexOf(full, t1, 0)
            if (idx1 != -1) {
                System.arraycopy(r1, 0, full, idx1, r1.size)
                modified = true
            }
            val idx2 = indexOf(full, t2, 0)
            if (idx2 != -1) {
                System.arraycopy(r2, 0, full, idx2, r2.size)
                modified = true
            }
            if (modified) {
                AtomicFileWriter.writeBytes(bashFile, full)
                bashFile.setExecutable(true, false)
                Log.i(TAG, "successfully patched hardcoded profile paths in bash binary: $bashFile")
            }
            if (marker != null) {
                val updatedStamp = "${bashFile.length()}:${bashFile.lastModified()}"
                try {
                    AtomicFileWriter.writeText(marker, "$updatedStamp\n")
                } catch (_: Exception) {
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "cannot patch bash binary $bashFile: ${t.message}")
        }
    }

    private fun resolveBashPatchMarker(bashFile: File): File? {
        val parent = bashFile.parentFile ?: return null
        val prefixDir = if (parent.name == "bin") parent.parentFile else parent
        return prefixDir?.let { File(it, ".agy-bash-patched") }
    }

    private fun rewriteIn(dir: File, newPrefix: String): Int {
        val children = dir.listFiles() ?: return 0
        var rewritten = 0
        for (child in children) {
            if (TextFileDetector.isSymlink(child)) continue
            if (child.isDirectory) {
                rewritten += rewriteIn(child, newPrefix)
            } else if (child.isFile && rewriteFile(child, newPrefix)) {
                rewritten++
            }
        }
        return rewritten
    }

    private fun rewriteFile(file: File, newPrefix: String): Boolean {
        val full = try {
            FileInputStream(file).use { IoUtil.readAllBytes(it) }
        } catch (_: IOException) {
            return false
        }
        if (!TextFileDetector.isTextFile(full)) return false
        val content = String(full, StandardCharsets.ISO_8859_1)
        if (!content.contains(EnvPaths.PREFIX_MARKER)) return false
        val replaced = EnvPaths.TERMUX_ANY_PREFIX.matcher(content)
            .replaceAll(Matcher.quoteReplacement(newPrefix))
        if (replaced == content) return false
        return AtomicFileWriter.writeBytes(file, replaced.toByteArray(StandardCharsets.ISO_8859_1))
    }

    @JvmStatic
    fun patchElfBinaries(root: File, targetPrefix: String): Int {
        val pkg = extractPackageName(targetPrefix)
        if (pkg.isEmpty() || pkg.length > 10) return 0
        val paddedPkg = pkg.padEnd(10, '/')

        val marker = File(root, ".agy-elf-patched")
        val expectedMarker = "$paddedPkg:${BuildConfig.APP_VERSION_CODE}"
        if (marker.isFile) {
            try {
                val existing = FileInputStream(marker).use { IoUtil.readAll(it, "UTF-8").trim() }
                if (expectedMarker == existing) return 0
            } catch (_: Exception) {
            }
        }

        val targetData = "/data/data/com.termux".toByteArray(StandardCharsets.ISO_8859_1)
        val replaceData = "/data/data/$paddedPkg".toByteArray(StandardCharsets.ISO_8859_1)
        val targetUser = "/data/user/0/com.termux".toByteArray(StandardCharsets.ISO_8859_1)
        val replaceUser = "/data/user/0/$paddedPkg".toByteArray(StandardCharsets.ISO_8859_1)

        var patched = 0
        for (dirName in arrayOf("bin", "lib", "libexec")) {
            val dir = File(root, dirName)
            if (dir.isDirectory) {
                patched += patchElfInDir(dir, targetData, replaceData)
                patched += patchElfInDir(dir, targetUser, replaceUser)
            }
        }
        if (patched > 0) Log.i(TAG, "rewrote DT_RUNPATH/termux path prefixes in $patched ELF file(s) -> $paddedPkg")
        try {
            AtomicFileWriter.writeText(marker, "$expectedMarker\n")
        } catch (_: Exception) {
        }
        return patched
    }

    private fun extractPackageName(path: String?): String {
        path ?: return "com.agy"
        val parts = path.split("/")
        for (i in parts.indices) {
            if (parts[i] == "data" || parts[i].matches(Regex("user|0|[0-9]+"))) {
                if (i + 1 < parts.size && parts[i + 1].contains(".")) return parts[i + 1]
            }
        }
        return "com.agy"
    }

    private fun patchElfInDir(dir: File, target: ByteArray, replacement: ByteArray): Int {
        val files = dir.listFiles() ?: return 0
        var count = 0
        for (f in files) {
            if (TextFileDetector.isSymlink(f)) continue
            if (f.isDirectory) {
                count += patchElfInDir(f, target, replacement)
            } else if (f.isFile && patchElfFile(f, target, replacement)) {
                count++
            }
        }
        return count
    }

    @JvmStatic
    fun patchElfFile(file: File, target: ByteArray, replacement: ByteArray): Boolean {
        if (file.length() < 16L) return false
        return try {
            val full = FileInputStream(file).use { IoUtil.readAllBytes(it) }
            if (full.size < 18 ||
                full[0] != 0x7f.toByte() ||
                full[1] != 'E'.code.toByte() ||
                full[2] != 'L'.code.toByte() ||
                full[3] != 'F'.code.toByte()
            ) {
                return false
            }
            var modified = false
            var idx = 0
            while (true) {
                idx = indexOf(full, target, idx)
                if (idx == -1) break
                System.arraycopy(replacement, 0, full, idx, replacement.size)
                idx += replacement.size
                modified = true
            }
            if (modified) {
                AtomicFileWriter.writeBytes(file, full)
                file.setExecutable(true, false)
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            Log.w(TAG, "failed patching ELF file $file: ${t.message}")
            false
        }
    }

    private fun indexOf(source: ByteArray, target: ByteArray, start: Int): Int {
        if (target.isEmpty() || source.size < target.size || start < 0) return -1
        for (i in start..(source.size - target.size)) {
            var match = true
            for (j in target.indices) {
                if (source[i + j] != target[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
