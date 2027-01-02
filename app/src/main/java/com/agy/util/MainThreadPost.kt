package com.agy.util

import android.os.Handler
import android.os.Looper

/** Posts work to the main looper; used by JS bridges and painters. */
object MainThreadPost {
    private val MAIN = Handler(Looper.getMainLooper())

    @JvmStatic
    fun post(runnable: Runnable) {
        MAIN.post(runnable)
    }
}
