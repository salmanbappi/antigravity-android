package com.agy.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import com.agy.util.MainThreadPost
import java.util.concurrent.atomic.AtomicLong

/** Owns the persisted theme mode and resolved current context. */
class ThemeController(context: Context) {
    private val appContext: Context = context.applicationContext
    private var currentContext: Context? = context
    private var mode: Int = ThemePrefs.load(appContext)
    private val themeGeneration = AtomicLong(0)

    fun updateContext(context: Context?) {
        if (context != null) {
            currentContext = context
        }
    }

    fun mode(): Int = mode

    fun setMode(newMode: Int) {
        if (newMode < ThemeColors.MODE_SYSTEM || newMode > ThemeColors.MODE_LIGHT) return
        mode = newMode
        themeGeneration.incrementAndGet()
        ThemePrefs.save(appContext, newMode)
    }

    fun setTheme(theme: String?): Boolean {
        when {
            ThemeColors.THEME_LIGHT.equals(theme, ignoreCase = true) -> setMode(ThemeColors.MODE_LIGHT)
            ThemeColors.THEME_DARK.equals(theme, ignoreCase = true) -> setMode(ThemeColors.MODE_DARK)
            "system".equals(theme, ignoreCase = true) || "default".equals(theme, ignoreCase = true) ->
                setMode(ThemeColors.MODE_SYSTEM)
            else -> return false
        }
        val expectedGen = themeGeneration.incrementAndGet()
        val dark = isDark()
        LauncherIconSwitcher.scheduleSwitch(dark)
        val activity = currentContext as? Activity
        if (activity != null) {
            MainThreadPost.post {
                if (themeGeneration.get() != expectedGen || isDark() != dark) return@post
                ActivityPainter.apply(activity, dark)
            }
        }
        return true
    }

    fun setThemeByUser(theme: String?): Boolean = setTheme(theme)

    fun onVisualThemeChanged(visual: String?) {
        val dark = "dark".equals(visual, ignoreCase = true)
        if (dark != isDark()) return
        val expectedGen = themeGeneration.incrementAndGet()
        LauncherIconSwitcher.scheduleSwitch(dark)
        val activity = currentContext as? Activity
        if (activity != null) {
            MainThreadPost.post {
                if (themeGeneration.get() != expectedGen || isDark() != dark) return@post
                ActivityPainter.apply(activity, dark)
            }
        }
    }

    fun applyToActivity(activity: Activity?) {
        if (activity != null) {
            themeGeneration.incrementAndGet()
            ActivityPainter.apply(activity, isDark())
        }
    }

    fun getTheme(): String = getThemeForConfig(null)

    fun getThemeForConfig(config: Configuration?): String =
        if (isDarkForConfig(config)) ThemeColors.THEME_DARK else ThemeColors.THEME_LIGHT

    fun isDark(): Boolean = isDarkForConfig(null)

    fun isDarkForConfig(config: Configuration?): Boolean {
        val ctx = currentContext ?: appContext
        return ThemeResolver.isDark(mode, config, ctx)
    }

    fun isDark(context: Context?): Boolean {
        val ctx = context ?: currentContext ?: appContext
        return ThemeResolver.isDark(mode, null, ctx)
    }

    fun isSystemDark(): Boolean = isSystemDarkForConfig(null)

    fun isSystemDarkForConfig(config: Configuration?): Boolean {
        val ctx = currentContext ?: appContext
        return ThemeResolver.isSystemDark(config, ctx)
    }

    fun getSystemTheme(): String = getSystemThemeForConfig(null)

    fun getSystemThemeForConfig(config: Configuration?): String =
        if (isSystemDarkForConfig(config)) ThemeColors.THEME_DARK else ThemeColors.THEME_LIGHT

    fun getBackgroundColor(): Int = if (isDark()) ThemeColors.COLOR_DARK else ThemeColors.COLOR_LIGHT

    fun getBackgroundHex(): String = if (isDark()) ThemeColors.BG_DARK_HEX else ThemeColors.BG_LIGHT_HEX

    fun getForegroundHex(): String = if (isDark()) ThemeColors.FG_DARK_HEX else ThemeColors.FG_LIGHT_HEX

    fun isLauncherDark(): Boolean = isDark()

    fun applyLauncherIcon() {
        LauncherIconSwitcher.apply(currentContext ?: appContext, isLauncherDark())
    }
}
