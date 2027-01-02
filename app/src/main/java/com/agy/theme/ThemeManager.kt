package com.agy.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.webkit.WebView

/**
 * Three user modes (system/dark/light) collapse to two real themes:
 * dark #101010 and light #ffffff. Thin facade over the theme helpers.
 */
class ThemeManager(context: Context) {
    private val controller = ThemeController(context)

    fun updateContext(context: Context?) = controller.updateContext(context)
    fun mode(): Int = controller.mode()
    fun setTheme(theme: String?): Boolean = controller.setTheme(theme)
    fun setThemeByUser(theme: String?): Boolean = controller.setThemeByUser(theme)
    fun onVisualThemeChanged(visual: String?) = controller.onVisualThemeChanged(visual)
    fun getTheme(): String = controller.getTheme()
    fun getThemeForConfig(config: Configuration?): String = controller.getThemeForConfig(config)
    fun getSystemTheme(): String = controller.getSystemTheme()
    fun getSystemThemeForConfig(config: Configuration?): String = controller.getSystemThemeForConfig(config)
    fun isSystemDark(): Boolean = controller.isSystemDark()
    fun isDark(): Boolean = controller.isDark()
    fun getBackgroundColor(): Int = controller.getBackgroundColor()
    fun getBackgroundHex(): String = controller.getBackgroundHex()
    fun getForegroundHex(): String = controller.getForegroundHex()
    fun applyLauncherIcon() = controller.applyLauncherIcon()
    fun applyToActivity(activity: Activity?) = controller.applyToActivity(activity)
    fun applyToWebView(webView: WebView?) = WebViewPainter.apply(webView, controller.getBackgroundColor())
}
