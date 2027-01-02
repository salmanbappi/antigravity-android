package com.agy.oauth

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets

/** Null-safe handle to the core's persisted OAuth token file. */
object OAuthTokenStore {
    private const val MAX_SCAN = 8192

    @JvmStatic
    fun tokenFile(context: Context?): File? {
        context ?: return null
        return File(File(context.filesDir, OAuthConstants.TOKEN_DIR), OAuthConstants.TOKEN_NAME)
    }

    @JvmStatic
    fun hasToken(context: Context?): Boolean {
        val file = tokenFile(context)
        if (file == null || !file.isFile || file.length() == 0L) return false
        return try {
            FileInputStream(file).use { input ->
                val buf = ByteArray(file.length().coerceAtMost(MAX_SCAN.toLong()).toInt())
                val n = input.read(buf)
                if (n <= 0) return false
                val text = String(buf, 0, n, StandardCharsets.UTF_8)
                !isNullOrBlankToken(text)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isNullOrBlankToken(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return true
        val at = t.indexOf("\"token\"")
        if (at < 0) return false
        val colon = t.indexOf(':', at)
        if (colon < 0) return false
        var i = colon + 1
        while (i < t.length && Character.isWhitespace(t[i])) i++
        return t.startsWith("null", i)
    }
}
