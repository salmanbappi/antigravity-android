package com.agy.theme

/** Resolved colors and mode names. Three modes collapse to two real themes. */
object ThemeColors {
    const val MODE_SYSTEM = 0
    const val MODE_DARK = 1
    const val MODE_LIGHT = 2

    const val COLOR_DARK = 0xFF101010.toInt()
    const val COLOR_LIGHT = 0xFFFFFFFF.toInt()

    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"

    const val BG_DARK_HEX = "#101010"
    const val BG_LIGHT_HEX = "#ffffff"
    const val FG_DARK_HEX = "#ffffff"
    const val FG_LIGHT_HEX = "#101010"
}
