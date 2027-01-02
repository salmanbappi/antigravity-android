package com.agy.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/** Ref-counted and lease-based partial wake lock + Wi-Fi lock manager (`agy::core`). */
class WakeLockHolder {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refTags = HashMap<String, Int>()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var appContext: Context? = null

    @Volatile
    private var serviceActive = false
    private var leaseUntilElapsedMs = 0L

    @Volatile
    private var lastThrottledRenewElapsedMs = 0L

    private val evaluateRunnable = Runnable {
        synchronized(lock) { syncHardwareWakeLockLocked() }
    }

    fun setServiceActive(context: Context?, active: Boolean) {
        synchronized(lock) {
            if (context != null) appContext = context.applicationContext
            serviceActive = active
            if (active) {
                val bootUntil = SystemClock.elapsedRealtime() + BOOT_LEASE_MS
                if (bootUntil > leaseUntilElapsedMs) leaseUntilElapsedMs = bootUntil
            } else {
                refTags.clear()
                leaseUntilElapsedMs = 0L
                lastThrottledRenewElapsedMs = 0L
            }
            syncHardwareWakeLockLocked()
        }
    }

    fun endBootLease(context: Context?) {
        synchronized(lock) {
            if (context != null) appContext = context.applicationContext
            if (!serviceActive) return
            val capped = SystemClock.elapsedRealtime() + POST_BOOT_GRACE_MS
            if (leaseUntilElapsedMs > capped) leaseUntilElapsedMs = capped
            syncHardwareWakeLockLocked()
        }
    }

    fun setTagHeld(context: Context?, tag: String?, held: Boolean) {
        if (tag.isNullOrEmpty()) return
        synchronized(lock) {
            if (context != null) appContext = context.applicationContext
            if (held) refTags[tag] = 1 else refTags.remove(tag)
            syncHardwareWakeLockLocked()
        }
    }

    fun acquireRef(context: Context?, tag: String?) {
        if (tag.isNullOrEmpty()) return
        synchronized(lock) {
            if (context != null) appContext = context.applicationContext
            refTags[tag] = (refTags[tag] ?: 0) + 1
            syncHardwareWakeLockLocked()
        }
    }

    fun releaseRef(tag: String?) {
        if (tag.isNullOrEmpty()) return
        synchronized(lock) {
            val count = refTags[tag] ?: return
            if (count <= 1) refTags.remove(tag) else refTags[tag] = count - 1
            syncHardwareWakeLockLocked()
        }
    }

    fun renewLease(context: Context?, durationMs: Long) {
        if (!serviceActive) return
        val clamped = durationMs.coerceIn(1_000L, MAX_LEASE_MS)
        synchronized(lock) {
            if (context != null) appContext = context.applicationContext
            if (!serviceActive) return
            val target = SystemClock.elapsedRealtime() + clamped
            if (target > leaseUntilElapsedMs) leaseUntilElapsedMs = target
            syncHardwareWakeLockLocked()
        }
    }

    fun renewLeaseThrottled(context: Context?, durationMs: Long, minIntervalMs: Long) {
        if (!serviceActive) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastThrottledRenewElapsedMs < minIntervalMs) return
        lastThrottledRenewElapsedMs = now
        renewLease(context, durationMs)
    }

    fun acquire(context: Context?) {
        setServiceActive(context, true)
    }

    fun release() {
        setServiceActive(null, false)
    }

    fun isHeld(): Boolean = synchronized(lock) { wakeLock?.isHeld == true }

    fun isWifiHeld(): Boolean = synchronized(lock) { wifiLock?.isHeld == true }

    @Suppress("DEPRECATION")
    private fun acquireWifiLockLocked() {
        val ctx = appContext
        if (wifiLock == null && ctx != null) {
            try {
                val wm = ctx.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    val mode = if (Build.VERSION.SDK_INT >= 29) {
                        WIFI_MODE_FULL_LOW_LATENCY_API29
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm.createWifiLock(mode, "agy::core_wifi").apply { setReferenceCounted(false) }
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "wifilock creation failed", e)
            }
        }
        val wl = wifiLock
        if (wl != null && !wl.isHeld) {
            try {
                wl.acquire()
            } catch (e: RuntimeException) {
                Log.w(TAG, "wifilock acquire failed", e)
            }
        }
    }

    private fun releaseWifiLockLocked() {
        val wl = wifiLock
        if (wl != null && wl.isHeld) {
            try {
                wl.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "wifilock release failed", e)
            }
        }
    }

    private fun syncHardwareWakeLockLocked() {
        mainHandler.removeCallbacks(evaluateRunnable)
        val now = SystemClock.elapsedRealtime()
        val hasRefs = refTags.isNotEmpty()
        val hasLease = now < leaseUntilElapsedMs
        val shouldHold = serviceActive && (hasRefs || hasLease)

        if (!shouldHold) {
            leaseUntilElapsedMs = 0L
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                try {
                    wl.release()
                } catch (e: Exception) {
                    Log.w(TAG, "wakelock release failed", e)
                }
            }
            releaseWifiLockLocked()
            return
        }

        val ctx = appContext
        if (wakeLock == null && ctx != null) {
            try {
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agy::core")?.apply {
                    setReferenceCounted(false)
                }
            } catch (e: Exception) {
                Log.w(TAG, "wakelock creation failed", e)
            }
        }
        val wl = wakeLock ?: return

        val osTimeoutMs: Long
        val nextCheckDelayMs: Long
        if (hasRefs) {
            osTimeoutMs = MAX_TAG_HOLD_MS
            nextCheckDelayMs = TAG_REFRESH_INTERVAL_MS
        } else {
            val remaining = (leaseUntilElapsedMs - now).coerceAtLeast(100L)
            osTimeoutMs = (remaining + 1_000L).coerceAtMost(MAX_TAG_HOLD_MS)
            nextCheckDelayMs = remaining
        }

        try {
            wl.acquire(osTimeoutMs)
        } catch (e: Exception) {
            Log.w(TAG, "wakelock acquire failed", e)
        }
        acquireWifiLockLocked()
        mainHandler.postDelayed(evaluateRunnable, nextCheckDelayMs)
    }

    companion object {
        private const val TAG = "WakeLockHolder"
        const val BOOT_LEASE_MS = 90_000L
        const val POST_BOOT_GRACE_MS = 10_000L
        const val ACTIVITY_LEASE_MS = 60_000L
        const val RPC_LEASE_MS = 45_000L
        const val PAUSE_GRACE_LEASE_MS = 15_000L
        const val MAX_LEASE_MS = 300_000L
        private const val MAX_TAG_HOLD_MS = 10L * 60L * 1000L
        private const val TAG_REFRESH_INTERVAL_MS = MAX_TAG_HOLD_MS - 15_000L
        private const val WIFI_MODE_FULL_LOW_LATENCY_API29 = 4
        private val SHARED = WakeLockHolder()

        @JvmStatic
        fun getShared(): WakeLockHolder = SHARED
    }
}
