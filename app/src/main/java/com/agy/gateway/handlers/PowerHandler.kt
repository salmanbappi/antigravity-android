package com.agy.gateway.handlers

import android.content.Context
import android.os.PowerManager
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Manages tagged Android Partial WakeLocks for long-running autonomous tasks. */
class PowerHandler(context: Context) {
    private val context: Context = context.applicationContext
    private val powerManager: PowerManager? =
        this.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val locks = ConcurrentHashMap<String, PowerManager.WakeLock>()

    fun handle(payload: JSONObject): JSONObject {
        val resp = JSONObject()
        try {
            val action = payload.optString("action", "acquire")
            val tag = payload.optString("tag", "agy_task")
            val timeoutMs = payload.optLong("timeout_ms", 0)

            val pm = powerManager
            if (pm == null) {
                resp.put("ok", false)
                resp.put("error", "PowerManager unavailable")
                return resp
            }

            cleanupUnheld()

            if (action.equals("release", ignoreCase = true)) {
                val lock = locks.remove(tag)
                if (lock != null && lock.isHeld) {
                    lock.release()
                    Log.d(TAG, "Released wakelock: $tag")
                }
                resp.put("ok", true)
                resp.put("held", false)
                return resp
            }

            if (action.equals("status", ignoreCase = true)) {
                val lock = locks[tag]
                val held = lock != null && lock.isHeld
                if (lock != null && !held) locks.remove(tag, lock)
                resp.put("ok", true)
                resp.put("held", held)
                resp.put("tag", tag)
                return resp
            }

            val lock = locks.compute(tag) { k, existing ->
                if (existing != null && existing.isHeld) existing
                else pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "com.agy:wakelock:$k")
            }!!

            if (!lock.isHeld) {
                if (timeoutMs > 0) lock.acquire(timeoutMs) else lock.acquire()
                Log.d(TAG, "Acquired wakelock: $tag${if (timeoutMs > 0) " timeout=${timeoutMs}ms" else ""}")
            }

            val isHeld = lock.isHeld
            if (!isHeld) locks.remove(tag, lock)

            resp.put("ok", true)
            resp.put("held", isHeld)
            resp.put("tag", tag)
        } catch (e: Exception) {
            Log.w(TAG, "wakelock error: ${e.message}")
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }

    private fun cleanupUnheld() {
        val it = locks.entries.iterator()
        while (it.hasNext()) {
            val lock = it.next().value
            if (!lock.isHeld) it.remove()
        }
    }

    fun releaseAll() {
        for (tag in locks.keys) {
            val lock = locks.remove(tag)
            if (lock != null && lock.isHeld) {
                try {
                    lock.release()
                } catch (_: Exception) {
                }
            }
        }
        locks.clear()
    }

    companion object {
        private const val TAG = "PowerHandler"
    }
}
