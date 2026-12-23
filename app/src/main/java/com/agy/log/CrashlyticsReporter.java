package com.agy.log;

import android.content.Context;
import android.util.Log;

import com.agy.BuildConfig;
import com.google.firebase.FirebaseApp;
import com.google.firebase.crashlytics.FirebaseCrashlytics;

/**
 * Safe wrapper around the official Firebase Crashlytics SDK.
 * Captures fatal crashes and ANRs automatically via FirebaseCrashlytics,
 * and exposes helpers for custom keys, breadcrumb logs, and non-fatal reports.
 */
public final class CrashlyticsReporter {

    private static final String TAG = "CrashlyticsReporter";
    private static volatile boolean initialized = false;

    private CrashlyticsReporter() {
    }

    public static void init(Context context) {
        if (initialized || context == null) {
            return;
        }
        try {
            Context appCtx = context.getApplicationContext();
            if (FirebaseApp.getApps(appCtx).isEmpty()) {
                FirebaseApp.initializeApp(appCtx);
            }
            FirebaseCrashlytics crashlytics = FirebaseCrashlytics.getInstance();
            crashlytics.setCrashlyticsCollectionEnabled(true);
            crashlytics.setCustomKey("application_id", BuildConfig.APPLICATION_ID);
            crashlytics.setCustomKey("app_version", BuildConfig.APP_VERSION_NAME);
            crashlytics.setCustomKey("core_version", BuildConfig.CORE_VERSION);
            crashlytics.setCustomKey("debug_build", BuildConfig.DEBUG);
            crashlytics.log("Crashlytics initialized for " + BuildConfig.APPLICATION_ID + " v" + BuildConfig.APP_VERSION_NAME);
            initialized = true;
            Log.i(TAG, "Firebase Crashlytics initialized");
        } catch (Throwable t) {
            Log.w(TAG, "Firebase Crashlytics initialization skipped: " + t.getMessage());
        }
    }

    public static void log(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        try {
            FirebaseCrashlytics.getInstance().log(LogRedactor.redact(message));
        } catch (Throwable ignored) {
        }
    }

    public static void setCustomKey(String key, String value) {
        if (key == null || value == null) {
            return;
        }
        try {
            FirebaseCrashlytics.getInstance().setCustomKey(key, value);
        } catch (Throwable ignored) {
        }
    }

    public static void setUserId(String userId) {
        if (userId == null) {
            return;
        }
        try {
            FirebaseCrashlytics.getInstance().setUserId(userId);
        } catch (Throwable ignored) {
        }
    }

    public static void recordNonFatal(Throwable throwable) {
        recordNonFatal(null, throwable);
    }

    public static void recordNonFatal(String contextMessage, Throwable throwable) {
        if (throwable == null) {
            return;
        }
        try {
            FirebaseCrashlytics crashlytics = FirebaseCrashlytics.getInstance();
            if (contextMessage != null && !contextMessage.isEmpty()) {
                crashlytics.log(LogRedactor.redact(contextMessage));
            }
            crashlytics.recordException(throwable);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Records a non-fatal native core crash exit reported by CoreProcessSupervisor.
     */
    public static void recordCoreExit(int exitCode, long uptimeMs, String errorDescription) {
        try {
            FirebaseCrashlytics crashlytics = FirebaseCrashlytics.getInstance();
            crashlytics.setCustomKey("core_last_exit_code", exitCode);
            crashlytics.setCustomKey("core_last_uptime_ms", uptimeMs);
            String msg = "Core exited unexpectedly (code=" + exitCode + ", uptimeMs=" + uptimeMs + "): "
                    + LogRedactor.redact(errorDescription);
            crashlytics.log(msg);
            crashlytics.recordException(new RuntimeException(msg));
        } catch (Throwable ignored) {
        }
    }
}
