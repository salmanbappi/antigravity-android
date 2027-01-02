package com.agy.fs

import android.content.Context
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Safely deletes a local project directory on Android storage with strict
 * allowlist/denylist enforcement and no-follow symlink semantics (API 24+).
 */
object ProjectFolderDeleter {
    private const val TAG = "ProjectFolderDeleter"
    private const val MAX_DELETE_DEPTH = 128

    private val FORBIDDEN_FILES_SUBTREES = setOf(
        ".gemini", ".config", ".local", ".cache", ".tmp", ".ssh", ".npm", ".android",
        "usr", "runtime", "web", "logs", "etc", "cache", "home", "tmp",
        "bin", "lib", "share", "var", "opt",
    )

    private val PROTECTED_FILES_CONTAINERS = setOf("projects")

    private val PROTECTED_EXTERNAL_TOP_LEVEL = setOf(
        "documents", "download", "downloads", "dcim", "pictures",
        "music", "movies", "android", "alarms", "notifications",
        "ringtones", "podcasts", "audiobooks", "recordings", "lost.dir",
    )

    class ValidationResult private constructor(
        @JvmField val ok: Boolean,
        @JvmField val canonicalDir: File?,
        canonicalPath: String?,
        error: String?,
    ) {
        @JvmField val canonicalPath: String = canonicalPath ?: ""
        @JvmField val error: String = error ?: ""

        companion object {
            internal fun success(dir: File, path: String) = ValidationResult(true, dir, path, "")
            internal fun failure(path: String, error: String) = ValidationResult(false, null, path, error)
        }
    }

    @JvmStatic
    fun validateTarget(context: Context?, rawPath: String?): ValidationResult {
        context ?: return ValidationResult.failure("", "Missing application context")
        val normalized = normalizeLocalPath(rawPath)
            ?: return ValidationResult.failure("", "Invalid or non-local project path")

        val rawFile = File(normalized)
        if (isSymlink(rawFile)) {
            return ValidationResult.failure(normalized, "Refusing to delete symbolic link")
        }
        if (!rawFile.exists()) {
            return ValidationResult.failure(normalized, "Project folder does not exist")
        }
        if (!rawFile.isDirectory) {
            return ValidationResult.failure(normalized, "Target path is not a directory")
        }

        val canonicalDir: File
        val canonicalPath: String
        try {
            canonicalDir = rawFile.canonicalFile
            canonicalPath = canonicalDir.path
        } catch (_: IOException) {
            return ValidationResult.failure(normalized, "Failed to canonicalize path")
        }

        if (!canonicalDir.exists() || !canonicalDir.isDirectory) {
            return ValidationResult.failure(canonicalPath, "Canonical target is not an existing directory")
        }
        if (isSymlink(canonicalDir)) {
            return ValidationResult.failure(canonicalPath, "Refusing to delete symbolic link")
        }
        if (isAllowedInFilesDir(context, canonicalPath)) {
            return ValidationResult.success(canonicalDir, canonicalPath)
        }
        if (isAllowedInExternalStorage(canonicalPath)) {
            return ValidationResult.success(canonicalDir, canonicalPath)
        }
        return ValidationResult.failure(canonicalPath, "Refusing to delete protected or out-of-scope directory")
    }

    @JvmStatic
    fun deleteProjectFolder(context: Context?, rawPath: String?): String {
        val validation = validateTarget(context, rawPath)
        if (!validation.ok) {
            return buildJson(false, validation.canonicalPath, validation.error)
        }
        return deleteValidatedDirectory(validation.canonicalDir, validation.canonicalPath)
    }

    @JvmStatic
    fun deleteValidatedDirectory(canonicalDir: File?, canonicalPath: String?): String {
        canonicalDir ?: return buildJson(false, canonicalPath, "Missing target directory")
        return try {
            val deleted = deleteRecursivelyNoFollow(canonicalDir, 0)
            if (!deleted && canonicalDir.exists()) {
                buildJson(false, canonicalPath, "Failed to delete project folder completely")
            } else {
                buildJson(true, canonicalPath, "")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error deleting project folder: $canonicalPath", t)
            buildJson(false, canonicalPath, "Error deleting project folder: ${t.message}")
        }
    }

    @JvmStatic
    fun buildJson(ok: Boolean, path: String?, error: String?): String {
        return try {
            JSONObject()
                .put("ok", ok)
                .put("path", path ?: "")
                .put("error", error ?: "")
                .toString()
        } catch (_: Exception) {
            """{"ok":false,"path":"","error":"JSON serialization error"}"""
        }
    }

    internal fun normalizeLocalPath(rawPath: String?): String? {
        rawPath ?: return null
        var s = rawPath.trim()
        if (s.isEmpty() || s.indexOf('\u0000') >= 0) return null

        val schemeIdx = s.indexOf("://")
        if (schemeIdx >= 0) {
            val scheme = s.substring(0, schemeIdx).lowercase(Locale.US)
            if (scheme != "file") return null
            s = s.substring(schemeIdx + 3)
            if (s.regionMatches(0, "localhost/", 0, 10, ignoreCase = true)) {
                s = s.substring(9)
            }
            if (!s.startsWith("/")) return null
            val q = s.indexOf('?')
            if (q >= 0) s = s.substring(0, q)
            val hash = s.indexOf('#')
            if (hash >= 0) s = s.substring(0, hash)
            s = decodePercentUtf8(s) ?: return null
            if (s.indexOf('\u0000') >= 0) return null
        }

        if (!s.startsWith("/")) return null
        while (s.length > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length - 1)
        }
        return s
    }

    private fun decodePercentUtf8(input: String): String? {
        if (input.indexOf('%') < 0) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        val len = input.length
        while (i < len) {
            val c = input[i]
            when {
                c == '%' -> {
                    if (i + 2 >= len) return null
                    val hi = Character.digit(input[i + 1], 16)
                    val lo = Character.digit(input[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out.write((hi shl 4) or lo)
                    i += 2
                }
                c.code < 0x80 -> out.write(c.code)
                else -> {
                    val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
                    out.write(bytes, 0, bytes.size)
                }
            }
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun isAllowedInFilesDir(context: Context, canonicalPath: String): Boolean {
        val filesDir = context.filesDir ?: return false
        val rootPath = try {
            filesDir.canonicalPath
        } catch (_: IOException) {
            return false
        }
        val prefix = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
        if (!canonicalPath.startsWith(prefix)) return false
        val rel = canonicalPath.substring(prefix.length)
        if (rel.isEmpty()) return false
        val segments = rel.split("/")
        if (segments.isEmpty() || segments[0].isEmpty()) return false
        val first = segments[0]
        val firstLower = first.lowercase(Locale.US)
        if (first.startsWith(".") || firstLower in FORBIDDEN_FILES_SUBTREES) return false
        if (firstLower in PROTECTED_FILES_CONTAINERS && segments.size < 2) return false
        return true
    }

    private fun isAllowedInExternalStorage(canonicalPath: String): Boolean {
        for (rootPath in getExternalRootPaths()) {
            if (rootPath.isEmpty()) continue
            val prefix = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
            if (!canonicalPath.startsWith(prefix)) continue
            val rel = canonicalPath.substring(prefix.length)
            if (rel.isEmpty()) return false
            val segments = rel.split("/")
            if (segments.isEmpty() || segments[0].isEmpty()) return false
            val first = segments[0]
            val firstLower = first.lowercase(Locale.US)
            if (first.startsWith(".") || firstLower == "android") return false
            if (segments.size == 1 && firstLower in PROTECTED_EXTERNAL_TOP_LEVEL) return false
            return true
        }
        return false
    }

    private fun getExternalRootPaths(): Array<String> {
        val extDir = try {
            Environment.getExternalStorageDirectory()?.canonicalPath
        } catch (_: Throwable) {
            null
        }
        val emulated = try {
            File("/storage/emulated/0").canonicalPath
        } catch (_: Throwable) {
            "/storage/emulated/0"
        }
        return if (extDir != null && extDir != emulated) arrayOf(extDir, emulated) else arrayOf(emulated)
    }

    internal fun isSymlink(file: File?): Boolean {
        file ?: return false
        try {
            val st = Os.lstat(file.absolutePath)
            if (st != null) return OsConstants.S_ISLNK(st.st_mode)
        } catch (_: Throwable) {
        }
        return try {
            val parent = file.parentFile
            val canonParent = parent?.canonicalFile
            val expected = if (canonParent != null) File(canonParent, file.name) else file
            expected.canonicalFile != expected.absoluteFile
        } catch (_: IOException) {
            false
        }
    }

    private fun deleteRecursivelyNoFollow(node: File?, depth: Int): Boolean {
        if (node == null || depth > MAX_DELETE_DEPTH) return false
        if (isSymlink(node)) return node.delete()
        if (node.isDirectory) {
            val children = node.listFiles()
            if (children != null) {
                for (child in children) {
                    if (!deleteRecursivelyNoFollow(child, depth + 1)) return false
                }
            }
        }
        return node.delete()
    }
}
