package com.agy.gateway.handlers

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import org.json.JSONObject

/** Handles device-level telemetry, haptic feedback, and toast notifications. */
class DeviceHandler(context: Context) {
    private val context: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    fun handleSystemInfo(): JSONObject {
        val resp = JSONObject()
        try {
            resp.put("ok", true)
            val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (batteryIntent != null) {
                val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                val status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                resp.put("battery", if (scale > 0) ((level / scale.toFloat()) * 100).toInt() else level)
                resp.put("charging", charging)
            }
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val net = cm.activeNetworkInfo
                resp.put("network", if (net != null && net.isConnected) net.typeName.lowercase() else "offline")
            }
            resp.put("storage_free_mb", context.filesDir.usableSpace / (1024 * 1024))
            val rt = Runtime.getRuntime()
            resp.put("memory_free_mb", (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024 * 1024))
        } catch (e: Exception) {
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }

    @Suppress("DEPRECATION")
    fun handleVibrate(payload: JSONObject): JSONObject {
        val resp = JSONObject()
        try {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vibrator != null && vibrator.hasVibrator()) {
                val duration = payload.optLong("duration_ms", 100)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    vibrator.vibrate(duration)
                }
                resp.put("ok", true)
            } else {
                resp.put("ok", false)
                resp.put("error", "vibrator not available")
            }
        } catch (e: Exception) {
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }

    fun handleToast(payload: JSONObject): JSONObject {
        val resp = JSONObject()
        try {
            val message = payload.optString("message", "")
            val isLong = "long".equals(payload.optString("duration"), ignoreCase = true)
            mainHandler.post {
                Toast.makeText(context, message, if (isLong) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            }
            resp.put("ok", true)
        } catch (e: Exception) {
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }
}
