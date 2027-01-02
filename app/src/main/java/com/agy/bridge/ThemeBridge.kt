package com.agy.bridge

import com.agy.theme.ThemeManager

/** Theme get/set exposed to the Web UI. */
class ThemeBridge(private val theme: ThemeManager?) {

    /**
     * Persist and apply the theme chosen in the Web UI, and switch the launcher
     * icon to match. Returns true when the mode was recognized.
     */
    fun setTheme(mode: String?): Boolean = theme != null && theme.setTheme(mode)

    fun setThemeByUser(mode: String?): Boolean = theme != null && theme.setThemeByUser(mode)

    fun onVisualThemeChanged(visual: String?) {
        theme?.onVisualThemeChanged(visual)
    }

    /** Effective persisted theme as "light"/"dark" (system mode resolved). */
    fun getTheme(): String = theme?.getTheme() ?: "dark"

    /** Current Android system theme as "light"/"dark". */
    fun getSystemTheme(): String = theme?.getSystemTheme() ?: "light"
}
