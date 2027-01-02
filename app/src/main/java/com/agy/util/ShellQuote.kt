package com.agy.util

/** POSIX single-quote a value unless it is already shell-safe. */
object ShellQuote {
    private val SAFE_REGEX = Regex("[A-Za-z0-9_./:=+-]+")

    @JvmStatic
    fun quote(value: String): String {
        if (SAFE_REGEX.matches(value)) return value
        return "'" + value.replace("'", "'\\''") + "'"
    }
}
