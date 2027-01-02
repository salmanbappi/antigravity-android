package com.agy.install

import android.util.Log
import com.agy.util.IoUtil
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher

/** Rewrites termux and `/usr/bin/env` shebangs to the app prefix, preserving interpreter args. */
object TermuxShebangRewriter {
    private const val TAG = "TermuxShebangRewriter"

    @JvmStatic
    @JvmOverloads
    fun rewrite(root: File, targetPrefix: String = root.absolutePath) {
        var rewritten = 0
        for (dir in EnvPaths.SCRIPT_DIRS) {
            rewritten += rewriteIn(File(root, dir), targetPrefix)
        }
        if (rewritten > 0) Log.i(TAG, "rewrote $rewritten termux shebang(s) -> $targetPrefix")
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
        if (file.length() < 2L) return false
        val head = ByteArray(256)
        val headLen = try {
            FileInputStream(file).use { IoUtil.readFully(it, head) }
        } catch (_: IOException) {
            return false
        }
        if (headLen < 4 || head[0] != '#'.code.toByte() || head[1] != '!'.code.toByte()) return false
        var nl = -1
        for (i in 2 until headLen) {
            if (head[i] == '\n'.code.toByte()) {
                nl = i
                break
            }
        }
        if (nl < 0 && headLen == head.size) return false
        val lineEnd = if (nl >= 0) nl else headLen
        var firstLine = String(head, 0, lineEnd, StandardCharsets.ISO_8859_1)
        if (firstLine.endsWith("\r")) firstLine = firstLine.dropLast(1)
        val isTermux = EnvPaths.TERMUX_SHEBANG.matcher(firstLine).matches()
        val isEnv = EnvPaths.ENV_SHEBANG.matcher(firstLine).matches()
        if (!isTermux && !isEnv) return false

        val full = try {
            FileInputStream(file).use { IoUtil.readAllBytes(it) }
        } catch (e: IOException) {
            Log.w(TAG, "cannot read $file: $e")
            return false
        }
        val content = String(full, StandardCharsets.ISO_8859_1)
        var replaced = content
        if (isTermux) {
            replaced = EnvPaths.TERMUX_SHEBANG_LINES.matcher(replaced)
                .replaceAll("#!${Matcher.quoteReplacement(newPrefix)}$2")
        }
        if (isEnv || EnvPaths.ENV_SHEBANG_LINES.matcher(replaced).find()) {
            replaced = EnvPaths.ENV_SHEBANG_LINES.matcher(replaced)
                .replaceAll("#!${Matcher.quoteReplacement(newPrefix)}/bin/$1$2")
        }
        if (replaced == content) return false
        return try {
            FileOutputStream(file).use { it.write(replaced.toByteArray(StandardCharsets.ISO_8859_1)) }
            true
        } catch (e: IOException) {
            Log.w(TAG, "cannot rewrite shebang $file: $e")
            false
        }
    }
}
