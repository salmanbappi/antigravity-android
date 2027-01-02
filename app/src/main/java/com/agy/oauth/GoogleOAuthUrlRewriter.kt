package com.agy.oauth

import android.net.Uri
import java.net.URLDecoder
import java.util.Locale

/**
 * Ensures Google OAuth 2.0 authorize URLs always show the full multi-account chooser
 * in the external browser while preserving existing query encodings verbatim.
 */
object GoogleOAuthUrlRewriter {
    @JvmStatic
    fun ensureAccountChooser(url: String?): String? {
        url ?: return null
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return url

        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return url
        }
        val scheme = uri.scheme
        val host = uri.host
        val path = uri.path
        if (scheme == null || !"https".equals(scheme, ignoreCase = true) ||
            host == null || !"accounts.google.com".equals(host, ignoreCase = true) ||
            !isOAuthAuthorizePath(path)
        ) {
            return url
        }

        val hashIdx = trimmed.indexOf('#')
        val beforeFragment = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val fragment = if (hashIdx >= 0) trimmed.substring(hashIdx) else ""

        val qIdx = beforeFragment.indexOf('?')
        if (qIdx < 0 || qIdx == beforeFragment.length - 1) return url

        val base = beforeFragment.substring(0, qIdx)
        val rawPairs = beforeFragment.substring(qIdx + 1).split("&")
        val outPairs = ArrayList<String>(rawPairs.size + 1)
        var promptSlotIndex = -1
        val extraPromptTokens = ArrayList<String>()

        for (pair in rawPairs) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val lowerKey = rawKey.lowercase(Locale.US)
            if (lowerKey == "login_hint" || lowerKey == "authuser") continue
            if (lowerKey == "prompt") {
                if (promptSlotIndex < 0) {
                    promptSlotIndex = outPairs.size
                    outPairs.add("")
                }
                collectPromptTokens(rawVal, extraPromptTokens)
                continue
            }
            outPairs.add(pair)
        }

        val promptValue = buildString {
            append("select_account")
            for (tok in extraPromptTokens) {
                append("%20").append(tok)
            }
        }
        val promptPair = "prompt=$promptValue"
        if (promptSlotIndex >= 0) outPairs[promptSlotIndex] = promptPair else outPairs.add(promptPair)

        return buildString(trimmed.length + 32) {
            append(base).append('?')
            outPairs.forEachIndexed { idx, p ->
                if (idx > 0) append('&')
                append(p)
            }
            append(fragment)
        }
    }

    private fun isOAuthAuthorizePath(path: String?): Boolean {
        path ?: return false
        val lower = path.lowercase(Locale.US)
        return lower.startsWith("/o/oauth2/") && (lower.endsWith("/auth") || lower.endsWith("/auth/"))
    }

    private fun collectPromptTokens(rawVal: String?, dest: MutableList<String>) {
        if (rawVal.isNullOrEmpty()) return
        val decoded = try {
            URLDecoder.decode(rawVal, "UTF-8")
        } catch (_: Exception) {
            rawVal.replace("%20", " ").replace('+', ' ')
        }
        for (tok in decoded.trim().split(Regex("\\s+"))) {
            if (tok.isEmpty()) continue
            val lower = tok.lowercase(Locale.US)
            if (lower == "select_account" || lower == "none") continue
            if (isSafePromptToken(lower) && lower !in dest) dest.add(lower)
        }
    }

    private fun isSafePromptToken(token: String): Boolean =
        token.isNotEmpty() && token.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
}
