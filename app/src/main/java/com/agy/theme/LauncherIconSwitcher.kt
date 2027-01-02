package com.agy.theme

import android.content.Context

/**
 * Dynamic launcher icon switcher (intentionally disabled).
 * Mutating launcher component state on Android 12+ terminates the app process
 * and severs the language_server parent pipe when backgrounded.
 */
object LauncherIconSwitcher {
    @JvmStatic
    @Synchronized
    fun scheduleSwitch(dark: Boolean) = Unit

    @JvmStatic
    @Synchronized
    fun apply(context: Context?, dark: Boolean) = Unit

    @JvmStatic
    @Synchronized
    fun onAppBackgrounded(context: Context?) = Unit
}
