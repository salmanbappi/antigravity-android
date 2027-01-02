package com.agy.shell

import android.content.Context

/**
 * Rootless shell access through the bundled Shizuku `rish` bridge.
 * No Shizuku API library is linked; `rish` is executed as a child process.
 */
class ShizukuBridge(context: Context) {
    private val locator = RishLocator(context)
    private val executor = RishExecutor(context)

    fun isAvailable(): Boolean {
        val rish = locator.rishBinary()
        return rish.isFile && rish.canExecute() && locator.hasDex()
    }

    fun isDexPresent(): Boolean = locator.hasDex()

    fun exec(cmd: String?): String = executor.exec(cmd)
}
