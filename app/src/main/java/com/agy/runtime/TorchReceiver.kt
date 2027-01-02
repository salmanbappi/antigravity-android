package com.agy.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log

/** Handles flashlight (torch) control requests via broadcast `com.agy.ACTION_TORCH`. */
open class TorchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || intent.action != "com.agy.ACTION_TORCH") return
        var enable = intent.getBooleanExtra("enabled", true)
        if (intent.hasExtra("state")) {
            val state = intent.getStringExtra("state")
            if ("off".equals(state, ignoreCase = true) || state == "0" || "false".equals(state, ignoreCase = true)) {
                enable = false
            } else if ("on".equals(state, ignoreCase = true) || state == "1" || "true".equals(state, ignoreCase = true)) {
                enable = true
            }
        }
        setTorchMode(context, enable)
    }

    companion object {
        private const val TAG = "TorchReceiver"

        @JvmStatic
        fun setTorchMode(context: Context?, enabled: Boolean) {
            context ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    val camManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
                    for (id in camManager.cameraIdList) {
                        try {
                            val chars = camManager.getCameraCharacteristics(id)
                            val flashAvailable = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)
                            val facing = chars.get(CameraCharacteristics.LENS_FACING)
                            if (flashAvailable == true) {
                                camManager.setTorchMode(id, enabled)
                                Log.i(TAG, "setTorchMode($id, $enabled) succeeded (facing=$facing)")
                                break
                            }
                        } catch (t: Throwable) {
                            Log.d(TAG, "Camera $id check/set failed: ${t.message}")
                        }
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "failed to toggle torch: ${e.message}")
                }
            }
        }
    }
}
