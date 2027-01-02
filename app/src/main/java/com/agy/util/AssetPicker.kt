package com.agy.util

import android.content.res.AssetManager
import java.io.IOException

/** Picks the first openable asset from an ordered candidate list. */
object AssetPicker {
    @JvmStatic
    fun pick(assets: AssetManager, vararg candidates: String): String? {
        for (asset in candidates) {
            try {
                assets.open(asset).use { return asset }
            } catch (_: IOException) {
                // try the next candidate
            }
        }
        return null
    }
}
