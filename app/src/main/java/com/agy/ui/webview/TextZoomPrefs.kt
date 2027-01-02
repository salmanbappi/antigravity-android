package com.agy.ui.webview

import android.content.Context

/** Persists the user's WebView text zoom percentage preference. */
object TextZoomPrefs {

    const val MIN_ZOOM = 50
    const val MAX_ZOOM = 200
    const val DEFAULT_ZOOM = 100

    private const val PREFS = "agy_prefs"
    private const val KEY_TEXT_ZOOM = "text_zoom"

    @JvmStatic
    fun clamp(zoom: Int): Int = maxOf(MIN_ZOOM, minOf(MAX_ZOOM, zoom))

    @JvmStatic
    fun getTextZoom(context: Context): Int {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_TEXT_ZOOM, DEFAULT_ZOOM)
        return clamp(raw)
    }

    @JvmStatic
    fun setTextZoom(context: Context, zoom: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_TEXT_ZOOM, clamp(zoom)).apply()
    }
}
