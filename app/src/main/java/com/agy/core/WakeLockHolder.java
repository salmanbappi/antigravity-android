package com.agy.core;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * Ref-counted and lease-based partial wake lock manager ({@code agy::core}).
 *
 * <p>Avoids holding a 24/7 partial wake lock when idle in the background: hardware
 * wake locks are acquired only while {@link CoreServerService} is active AND either
 * an explicit ref-counted tag (e.g. {@code ui_foreground}, {@code gateway},
 * {@code js_agent_turn}) is held or an activity lease (core boot, RPC/stream
 * activity, pause grace) has not yet expired. Every OS {@code acquire(timeout)}
 * is bounded by a safety cap so a leaked tag cannot keep the CPU awake indefinitely.
 */
public final class WakeLockHolder {

    private static final String TAG = "WakeLockHolder";

    public static final long BOOT_LEASE_MS = 90_000L;
    public static final long POST_BOOT_GRACE_MS = 10_000L;
    public static final long ACTIVITY_LEASE_MS = 60_000L;
    public static final long RPC_LEASE_MS = 45_000L;
    public static final long PAUSE_GRACE_LEASE_MS = 15_000L;
    public static final long MAX_LEASE_MS = 300_000L;
    private static final long MAX_TAG_HOLD_MS = 10L * 60L * 1000L;
    private static final long TAG_REFRESH_INTERVAL_MS = MAX_TAG_HOLD_MS - 15_000L;
    /** WifiManager.WIFI_MODE_FULL_LOW_LATENCY (API 29+); literal keeps API 28 android.jar compiling. */
    private static final int WIFI_MODE_FULL_LOW_LATENCY_API29 = 4;

    private static final WakeLockHolder SHARED = new WakeLockHolder();

    private final Object lock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Integer> refTags = new HashMap<>();

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Context appContext;
    private volatile boolean serviceActive = false;
    private long leaseUntilElapsedMs = 0L;
    private volatile long lastThrottledRenewElapsedMs = 0L;

    private final Runnable evaluateRunnable = new Runnable() {
        @Override
        public void run() {
            synchronized (lock) {
                syncHardwareWakeLockLocked();
            }
        }
    };

    public WakeLockHolder() {
    }

    public static WakeLockHolder getShared() {
        return SHARED;
    }

    /** Marks whether {@link CoreServerService} is active and grants/clears the boot lease. */
    public void setServiceActive(Context context, boolean active) {
        synchronized (lock) {
            if (context != null) {
                this.appContext = context.getApplicationContext();
            }
            this.serviceActive = active;
            if (active) {
                long bootUntil = SystemClock.elapsedRealtime() + BOOT_LEASE_MS;
                if (bootUntil > leaseUntilElapsedMs) {
                    leaseUntilElapsedMs = bootUntil;
                }
            } else {
                refTags.clear();
                leaseUntilElapsedMs = 0L;
                lastThrottledRenewElapsedMs = 0L;
            }
            syncHardwareWakeLockLocked();
        }
    }

    /** Shortens any remaining boot lease once the core finishes starting. */
    public void endBootLease(Context context) {
        synchronized (lock) {
            if (context != null) {
                this.appContext = context.getApplicationContext();
            }
            if (!serviceActive) {
                return;
            }
            long capped = SystemClock.elapsedRealtime() + POST_BOOT_GRACE_MS;
            if (leaseUntilElapsedMs > capped) {
                leaseUntilElapsedMs = capped;
            }
            syncHardwareWakeLockLocked();
        }
    }

    /** Sets an idempotent boolean hold for {@code tag} (prevents ref-count drift on lifecycle callbacks). */
    public void setTagHeld(Context context, String tag, boolean held) {
        if (tag == null || tag.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (context != null) {
                this.appContext = context.getApplicationContext();
            }
            if (held) {
                refTags.put(tag, 1);
            } else {
                refTags.remove(tag);
            }
            syncHardwareWakeLockLocked();
        }
    }

    /** Acquires a ref-counted hold for {@code tag}. Safe to call symmetrically from any thread. */
    public void acquireRef(Context context, String tag) {
        if (tag == null || tag.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (context != null) {
                this.appContext = context.getApplicationContext();
            }
            Integer count = refTags.get(tag);
            refTags.put(tag, count == null ? 1 : count + 1);
            syncHardwareWakeLockLocked();
        }
    }

    /** Releases one ref-count for {@code tag}, releasing the hardware lock when idle. */
    public void releaseRef(String tag) {
        if (tag == null || tag.isEmpty()) {
            return;
        }
        synchronized (lock) {
            Integer count = refTags.get(tag);
            if (count == null) {
                return;
            }
            if (count <= 1) {
                refTags.remove(tag);
            } else {
                refTags.put(tag, count - 1);
            }
            syncHardwareWakeLockLocked();
        }
    }

    /** Extends the timed lease by {@code durationMs} (clamped to {@link #MAX_LEASE_MS}). */
    public void renewLease(Context context, long durationMs) {
        if (!serviceActive) {
            return;
        }
        long clamped = Math.max(1_000L, Math.min(MAX_LEASE_MS, durationMs));
        synchronized (lock) {
            if (context != null) {
                this.appContext = context.getApplicationContext();
            }
            if (!serviceActive) {
                return;
            }
            long target = SystemClock.elapsedRealtime() + clamped;
            if (target > leaseUntilElapsedMs) {
                leaseUntilElapsedMs = target;
            }
            syncHardwareWakeLockLocked();
        }
    }

    /**
     * Fast-path throttled lease renewal for high-frequency streams/RPCs.
     * Avoids lock contention when called more frequently than {@code minIntervalMs}.
     */
    public void renewLeaseThrottled(Context context, long durationMs, long minIntervalMs) {
        if (!serviceActive) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastThrottledRenewElapsedMs < minIntervalMs) {
            return;
        }
        lastThrottledRenewElapsedMs = now;
        renewLease(context, durationMs);
    }

    /** Backward-compatible lease acquisition helper. */
    public void acquire(Context context) {
        setServiceActive(context, true);
    }

    /** Releases all holds and the underlying WakeLock immediately. */
    public void release() {
        setServiceActive(null, false);
    }

    /** Returns true if the underlying OS WakeLock is currently held (diagnostic/test helper). */
    public boolean isHeld() {
        synchronized (lock) {
            return wakeLock != null && wakeLock.isHeld();
        }
    }

    /** Returns true if the paired Wi-Fi lock is currently held (diagnostic/test helper). */
    public boolean isWifiHeld() {
        synchronized (lock) {
            return wifiLock != null && wifiLock.isHeld();
        }
    }

    @SuppressWarnings("deprecation")
    private void acquireWifiLockLocked() {
        if (wifiLock == null && appContext != null) {
            try {
                Context ctx = appContext.getApplicationContext();
                WifiManager wm = ctx != null ? (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE) : null;
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WIFI_MODE_FULL_LOW_LATENCY_API29
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "agy::core_wifi");
                    wifiLock.setReferenceCounted(false);
                }
            } catch (SecurityException | RuntimeException e) {
                Log.w(TAG, "wifilock creation failed", e);
            }
        }
        if (wifiLock != null && !wifiLock.isHeld()) {
            try {
                wifiLock.acquire();
            } catch (SecurityException | RuntimeException e) {
                Log.w(TAG, "wifilock acquire failed", e);
            }
        }
    }

    private void releaseWifiLockLocked() {
        if (wifiLock != null && wifiLock.isHeld()) {
            try {
                wifiLock.release();
            } catch (SecurityException | RuntimeException e) {
                Log.w(TAG, "wifilock release failed", e);
            }
        }
    }

    private void syncHardwareWakeLockLocked() {
        mainHandler.removeCallbacks(evaluateRunnable);
        long now = SystemClock.elapsedRealtime();
        boolean hasRefs = !refTags.isEmpty();
        boolean hasLease = now < leaseUntilElapsedMs;
        boolean shouldHold = serviceActive && (hasRefs || hasLease);

        if (!shouldHold) {
            leaseUntilElapsedMs = 0L;
            if (wakeLock != null && wakeLock.isHeld()) {
                try {
                    wakeLock.release();
                } catch (Exception e) {
                    Log.w(TAG, "wakelock release failed", e);
                }
            }
            releaseWifiLockLocked();
            return;
        }

        if (wakeLock == null && appContext != null) {
            try {
                PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agy::core");
                    wakeLock.setReferenceCounted(false);
                }
            } catch (Exception e) {
                Log.w(TAG, "wakelock creation failed", e);
            }
        }
        if (wakeLock == null) {
            return;
        }

        long osTimeoutMs;
        long nextCheckDelayMs;
        if (hasRefs) {
            osTimeoutMs = MAX_TAG_HOLD_MS;
            nextCheckDelayMs = TAG_REFRESH_INTERVAL_MS;
        } else {
            long remaining = Math.max(100L, leaseUntilElapsedMs - now);
            osTimeoutMs = Math.min(MAX_TAG_HOLD_MS, remaining + 1_000L);
            nextCheckDelayMs = remaining;
        }

        try {
            wakeLock.acquire(osTimeoutMs);
        } catch (Exception e) {
            Log.w(TAG, "wakelock acquire failed", e);
        }
        acquireWifiLockLocked();
        mainHandler.postDelayed(evaluateRunnable, nextCheckDelayMs);
    }
}
