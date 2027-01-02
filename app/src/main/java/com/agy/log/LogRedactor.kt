package com.agy.log

import java.util.regex.Pattern

/** Redacts tokens, keys, and authorization secrets from log lines and reports. */
object LogRedactor {
    private val BEARER_PATTERN = Pattern.compile("Bearer\\s+[A-Za-z0-9_\\-\\.~]+", Pattern.CASE_INSENSITIVE)
    private val CSRF_PATTERN = Pattern.compile("csrf[_-]?token[=:\\s]+([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE)
    private val KEY_PATTERN = Pattern.compile("(api[_-]?key|secret|password)[=:\\s]+([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE)

    @JvmStatic
    fun redact(line: String?): String? {
        if (line.isNullOrEmpty()) return line
        var s = BEARER_PATTERN.matcher(line).replaceAll("Bearer [REDACTED]")
        s = CSRF_PATTERN.matcher(s).replaceAll("csrf_token=[REDACTED]")
        s = KEY_PATTERN.matcher(s).replaceAll("$1=[REDACTED]")
        return s
    }
}
