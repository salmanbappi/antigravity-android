package com.agy.util

import android.net.Uri
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/** Redacts credentials and query strings before URLs enter logs or exported reports. */
object SensitiveDataRedactor {
    private val URL = Pattern.compile("(?i)(?:https?|wss?)://[^\\s\\\"'<>]+")
    private val SECRET_FIELD = Pattern.compile(
        "(?i)([\\\"]?(?:access[_-]?token|refresh[_-]?token|id[_-]?token|" +
            "csrf[_-]?token|auth[_-]?token|oauth[_-]?token|client[_-]?secret|" +
            "device[_-]?code|code[_-]?verifier|session[_-]?state|password|passwd|" +
            "api[_-]?key|secret)[\\\"]?" +
            "\\s*[:=]\\s*[\\\"]?)([^\\\"'\\s,;&}]+)",
    )
    private val SENSITIVE_HEADER = Pattern.compile(
        "(?i)([\\\"]?(?:authorization|cookie)[\\\"]?\\s*[:=]\\s*)[^,}\\r\\n]+",
    )
    private val BEARER = Pattern.compile(
        "(?i)(\\bBearer\\s+)[A-Za-z0-9._~+/-]+=*",
    )

    /** Returns only the scheme, host, and port; path, credentials, query and fragment are omitted. */
    @JvmStatic
    fun safeUrl(value: String?): String {
        if (value.isNullOrEmpty()) return "<url>"
        return try {
            val uri = Uri.parse(value)
            val scheme = uri.scheme
            val host = uri.host
            if (scheme == null || host.isNullOrEmpty()) return "<url>"
            val safe = StringBuilder()
                .append(scheme.lowercase(Locale.US))
                .append("://")
                .append(host)
            val port = uri.port
            if (port >= 0) safe.append(':').append(port)
            safe.append("/<redacted>").toString()
        } catch (_: Exception) {
            "<url>"
        }
    }

    /** Redacts full URL paths and sensitive token fields embedded in arbitrary log text. */
    @JvmStatic
    fun redactLine(line: String?): String? {
        if (line.isNullOrEmpty()) return line
        var result = line
        if (result.contains("://")) {
            val urls = URL.matcher(result)
            if (urls.find()) {
                val output = StringBuffer()
                do {
                    urls.appendReplacement(output, Matcher.quoteReplacement(safeUrl(urls.group())))
                } while (urls.find())
                urls.appendTail(output)
                result = output.toString()
            }
        }
        val hasDelimiter = result.indexOf(':') >= 0 || result.indexOf('=') >= 0
        if (hasDelimiter && hasSecretFieldHint(result)) {
            result = SECRET_FIELD.matcher(result).replaceAll("$1<redacted>")
        }
        if (hasDelimiter && (containsIgnoreCase(result, "authorization") ||
                containsIgnoreCase(result, "cookie"))
        ) {
            result = SENSITIVE_HEADER.matcher(result).replaceAll("$1<redacted>")
        }
        if (containsIgnoreCase(result, "bearer")) {
            result = BEARER.matcher(result).replaceAll("$1<redacted>")
        }
        return result
    }

    private fun hasSecretFieldHint(s: String): Boolean =
        containsIgnoreCase(s, "token") ||
            containsIgnoreCase(s, "secret") ||
            containsIgnoreCase(s, "code") ||
            containsIgnoreCase(s, "verifier") ||
            containsIgnoreCase(s, "state") ||
            containsIgnoreCase(s, "pass") ||
            containsIgnoreCase(s, "key")

    private fun containsIgnoreCase(haystack: String, needle: String): Boolean {
        val nLen = needle.length
        val limit = haystack.length - nLen
        for (i in 0..limit) {
            if (haystack.regionMatches(i, needle, 0, nLen, ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}
