package com.agy.gateway.handlers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Thread-safe handler for Android clipboard read and write operations. */
class ClipboardHandler(context: Context) {
    private val context: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    fun handle(payload: JSONObject): JSONObject {
        val resp = JSONObject()
        try {
            val action = payload.optString("action", "set")
            if (action.equals("get", ignoreCase = true)) {
                val clipText = AtomicReference("")
                val latch = CountDownLatch(1)
                mainHandler.post {
                    try {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        if (cm != null && cm.hasPrimaryClip()) {
                            val clip = cm.primaryClip
                            if (clip != null && clip.itemCount > 0) {
                                clip.getItemAt(0).text?.let { clipText.set(it.toString()) }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "get clipboard failed: ${e.message}")
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await(1500, TimeUnit.MILLISECONDS)
                resp.put("ok", true)
                resp.put("text", clipText.get())
                return resp
            }

            val text = payload.optString("text", "")
            mainHandler.post {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("antigravity", text))
                } catch (e: Exception) {
                    Log.w(TAG, "set clipboard failed: ${e.message}")
                }
            }
            resp.put("ok", true)
            resp.put("length", text.length)
        } catch (e: Exception) {
            Log.w(TAG, "clipboard error: ${e.message}")
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }

    companion object {
        private const val TAG = "ClipboardHandler"
    }
}
