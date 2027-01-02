package com.agy.theme

import android.content.Context
import android.content.res.Configuration

/** Resolves an explicit or system-following mode to darkness. */
object ThemeResolver {
    @JvmStatic
    fun isDark(mode: Int, context: Context?): Boolean = isDark(mode, null, context)

    @JvmStatic
    fun isDark(mode: Int, config: Configuration?, context: Context?): Boolean = when (mode) {
        ThemeColors.MODE_DARK -> true
        ThemeColors.MODE_LIGHT -> false
        else -> isSystemDark(config, context)
    }

    @JvmStatic
    fun isSystemDark(config: Configuration?, context: Context?): Boolean {
        if (config != null) {
            val uiMode = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (uiMode == Configuration.UI_MODE_NIGHT_YES) return true
            if (uiMode == Configuration.UI_MODE_NIGHT_NO) return false
        }
        context ?: return false
        try {
            val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (uiMode == Configuration.UI_MODE_NIGHT_YES) return true
            if (uiMode == Configuration.UI_MODE_NIGHT_NO) return false
        } catch (_: Exception) {
        }
        try {
            val appCtx = context.applicationContext
            if (appCtx != null && appCtx !== context) {
                val uiMode = appCtx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (uiMode == Configuration.UI_MODE_NIGHT_YES) return true
                if (uiMode == Configuration.UI_MODE_NIGHT_NO) return false
            }
        } catch (_: Exception) {
        }
        return false
    }
}
