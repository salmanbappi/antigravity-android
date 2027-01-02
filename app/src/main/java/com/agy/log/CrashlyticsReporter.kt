package com.agy.log

import android.content.Context
import android.util.Log
import com.agy.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Safe wrapper around the official Firebase Crashlytics SDK.
 * Captures fatal crashes and ANRs automatically via FirebaseCrashlytics,
 * and exposes helpers for custom keys, breadcrumb logs, and non-fatal reports.
 */
object CrashlyticsReporter {
    private const val TAG = "CrashlyticsReporter"

    @Volatile
    private var initialized = false

    @JvmStatic
    fun init(context: Context?) {
        if (initialized || context == null) return
        try {
            val appCtx = context.applicationContext
            if (FirebaseApp.getApps(appCtx).isEmpty()) {
                FirebaseApp.initializeApp(appCtx)
            }
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCrashlyticsCollectionEnabled(true)
            crashlytics.setCustomKey("application_id", BuildConfig.APPLICATION_ID)
            crashlytics.setCustomKey("app_version", BuildConfig.APP_VERSION_NAME)
            crashlytics.setCustomKey("core_version", BuildConfig.CORE_VERSION)
            crashlytics.setCustomKey("debug_build", BuildConfig.DEBUG)
            crashlytics.log("Crashlytics initialized for ${BuildConfig.APPLICATION_ID} v${BuildConfig.APP_VERSION_NAME}")
            initialized = true
            Log.i(TAG, "Firebase Crashlytics initialized")
        } catch (t: Throwable) {
            Log.w(TAG, "Firebase Crashlytics initialization skipped: ${t.message}")
        }
    }

    @JvmStatic
    fun log(message: String?) {
        if (message.isNullOrEmpty()) return
        try {
            FirebaseCrashlytics.getInstance().log(LogRedactor.redact(message) ?: "")
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun setCustomKey(key: String?, value: String?) {
        if (key == null || value == null) return
        try {
            FirebaseCrashlytics.getInstance().setCustomKey(key, value)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun setUserId(userId: String?) {
        userId ?: return
        try {
            FirebaseCrashlytics.getInstance().setUserId(userId)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun recordNonFatal(throwable: Throwable?) {
        recordNonFatal(null, throwable)
    }

    @JvmStatic
    fun recordNonFatal(contextMessage: String?, throwable: Throwable?) {
        throwable ?: return
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            if (!contextMessage.isNullOrEmpty()) {
                crashlytics.log(LogRedactor.redact(contextMessage) ?: "")
            }
            crashlytics.recordException(throwable)
        } catch (_: Throwable) {
        }
    }

    /** Records a non-fatal native core crash exit reported by CoreProcessSupervisor. */
    @JvmStatic
    fun recordCoreExit(exitCode: Int, uptimeMs: Long, errorDescription: String?) {
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCustomKey("core_last_exit_code", exitCode)
            crashlytics.setCustomKey("core_last_uptime_ms", uptimeMs)
            val msg = "Core exited unexpectedly (code=$exitCode, uptimeMs=$uptimeMs): ${LogRedactor.redact(errorDescription)}"
            crashlytics.log(msg)
            crashlytics.recordException(RuntimeException(msg))
        } catch (_: Throwable) {
        }
    }
}
