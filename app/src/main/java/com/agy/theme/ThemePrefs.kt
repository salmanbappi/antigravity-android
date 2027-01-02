package com.agy.theme

import android.content.Context

/** Persists the user's theme mode. */
object ThemePrefs {
    private const val PREFS = "agy_prefs"
    private const val KEY_MODE = "theme_mode_v3"

    @JvmStatic
    fun load(appContext: Context): Int =
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_MODE, ThemeColors.MODE_SYSTEM)

    @JvmStatic
    fun save(appContext: Context, mode: Int) {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_MODE, mode).apply()
    }
}
