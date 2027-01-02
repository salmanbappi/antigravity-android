package com.agy.core

/** Restart budget and exponential backoff for the core supervisor. */
object CoreRestartPolicy {
    const val SUSTAINED_READY_MS = 60000L
    const val MAX_RESTARTS = 3
    const val RESTART_BASE_MS = 1000L
    const val RESTART_MAX_MS = 30000L

    @JvmStatic
    fun delayFor(attempt: Int): Long {
        val shift = (attempt - 1).coerceAtMost(5)
        return (RESTART_BASE_MS shl shift).coerceAtMost(RESTART_MAX_MS)
    }
}
