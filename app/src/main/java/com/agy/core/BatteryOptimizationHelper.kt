package com.agy.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/** Queries and prompts once for Android Doze / battery optimization exemption. */
object BatteryOptimizationHelper {
    private const val TAG = "BatteryOptHelper"
    private const val PREFS_NAME = "agy_prefs"
    private const val KEY_PROMPTED = "battery_opt_prompted"

    @JvmStatic
    fun isIgnoringBatteryOptimizations(context: Context?): Boolean {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm == null || pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (t: Throwable) {
            Log.w(TAG, "battery optimization query failed: ${t.message}")
            true
        }
    }

    @JvmStatic
    fun maybePromptOnce(activity: Activity?) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (isIgnoringBatteryOptimizations(activity)) return
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_PROMPTED, false)) return
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${activity.packageName}")
            }
            activity.startActivity(intent)
            prefs.edit().putBoolean(KEY_PROMPTED, true).apply()
        } catch (e: Throwable) {
            Log.w(TAG, "cannot launch battery optimization prompt: ${e.message}")
        }
    }
}
