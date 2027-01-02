package com.agy.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.agy.oauth.OAuthManager
import com.agy.ui.MainActivity
import com.agy.util.SensitiveDataRedactor
import java.util.regex.Pattern

/** Dispatches external browser URLs and OAuth flows detected from stdout or ACTION_OPEN_URL broadcasts. */
class OpenUrlWatcher(context: Context) {
    private val appContext: Context = context.applicationContext
    private val oauth = OAuthManager()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastDispatchedUrl = ""

    @Volatile
    private var lastDispatchedTime = 0L

    private val openUrlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val url = intent?.getStringExtra("url")
            if (!url.isNullOrBlank()) {
                Log.i(TAG, "broadcast ACTION_OPEN_URL received: ${SensitiveDataRedactor.safeUrl(url)}")
                dispatchIfValid(url)
            }
        }
    }

    fun start() {
        try {
            val filter = IntentFilter("com.agy.ACTION_OPEN_URL")
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(openUrlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(openUrlReceiver, filter)
            }
            Log.i(TAG, "registered protected ACTION_OPEN_URL receiver")
        } catch (t: Throwable) {
            Log.w(TAG, "failed to register ACTION_OPEN_URL receiver: ${t.message}")
        }
    }

    fun stop() {
        try {
            appContext.unregisterReceiver(openUrlReceiver)
        } catch (_: Throwable) {
        }
    }

    fun handleStreamLine(line: String?) {
        line ?: return
        for (prefix in arrayOf("AGY_OPEN_URL=", "ANTIGRAVITY_OPEN_URL:", "ANTIGRAVITY_OPEN_URL=")) {
            val at = line.indexOf(prefix)
            if (at >= 0) {
                dispatchIfValid(line.substring(at + prefix.length).trim())
                return
            }
        }
        if (line.contains("accounts.google.com") || (line.contains("/auth/callback") && line.contains("http"))) {
            val m = URL_PATTERN.matcher(line)
            while (m.find()) {
                val candidate = m.group()
                if (!candidate.startsWith("http://") && !candidate.startsWith("https://")) continue
                if (candidate.contains("googleapis.com/oauth2/v2/userinfo") ||
                    candidate.contains("googleapis.com/auth") ||
                    candidate.contains("daily-cloudcode-pa.googleapis.com")
                ) {
                    continue
                }
                if (candidate.contains("accounts.google.com") ||
                    candidate.contains("/auth/callback") ||
                    candidate.contains("antigravity.google/auth")
                ) {
                    Log.i(TAG, "stream regex detected auth URL: ${SensitiveDataRedactor.safeUrl(candidate)}")
                    dispatchIfValid(candidate)
                }
            }
        }
    }

    fun dispatchIfValid(url: String?) {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) return
        if (trimmed.contains("googleapis.com/oauth2/v2/userinfo") ||
            trimmed.contains("googleapis.com/auth") ||
            trimmed.contains("daily-cloudcode-pa.googleapis.com")
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (trimmed == lastDispatchedUrl && (now - lastDispatchedTime) < 1500) return
        lastDispatchedUrl = trimmed
        lastDispatchedTime = now
        Log.i(TAG, "dispatching external URL: ${SensitiveDataRedactor.safeUrl(trimmed)}")
        mainHandler.post {
            val target: Context = MainActivity.activeActivity ?: appContext
            if (!oauth.openInBrowser(target, trimmed)) {
                Log.w(TAG, "no browser accepted the url: ${SensitiveDataRedactor.safeUrl(trimmed)}")
            }
        }
    }

    companion object {
        private const val TAG = "OpenUrlWatcher"
        private val URL_PATTERN =
            Pattern.compile("https?://[\\w\\-\\.\\~:\\?\\#\\[\\]\\@\\!\\$\\&\\'\\(\\)\\*\\+,;=%/]+")
    }
}
