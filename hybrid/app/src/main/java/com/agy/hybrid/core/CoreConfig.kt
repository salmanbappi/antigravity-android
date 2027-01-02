package com.agy.hybrid.core

import android.content.Context
import android.content.Intent

/**
 * Runtime connection settings for the local Go `language_server`.
 *
 * Defaults match `config/app.env` (port 45157 release / 45158 dev).
 * When embedded inside the main `com.agy` host, pass values directly from
 * `CoreServerService` and `CoreReadyProbe.matchesCert(...)`.
 */
data class CoreConfig(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val csrfToken: String = "",
    val pinnedCertSha256Hex: String = "",
    val trustLoopbackSelfSigned: Boolean = false,
) {
    val baseUrl: String
        get() = "https://$host:$port"

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 45157
        const val DEV_PORT = 45158

        const val EXTRA_PORT = "core_port"
        const val EXTRA_CSRF = "csrf_token"
        const val EXTRA_CERT_SHA256 = "core_cert_sha256"

        private const val PREFS_NAME = "agy_hybrid_prefs"
        private const val KEY_PORT = "core_port"
        private const val KEY_CSRF = "csrf_token"
        private const val KEY_CERT_PIN = "core_cert_sha256"
        private const val KEY_TRUST_SELF_SIGNED = "trust_loopback_self_signed"

        fun load(context: Context, intent: Intent?): CoreConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val intentPort = intent?.getIntExtra(EXTRA_PORT, 0) ?: 0
            val port = if (intentPort in 1..65535) intentPort else prefs.getInt(KEY_PORT, DEFAULT_PORT)
            val csrf = intent?.getStringExtra(EXTRA_CSRF)
                ?: prefs.getString(KEY_CSRF, "")
                ?: ""
            val pin = intent?.getStringExtra(EXTRA_CERT_SHA256)
                ?: prefs.getString(KEY_CERT_PIN, "")
                ?: ""
            val trustSelfSigned = prefs.getBoolean(KEY_TRUST_SELF_SIGNED, false)
            return CoreConfig(
                host = DEFAULT_HOST,
                port = port,
                csrfToken = csrf.trim(),
                pinnedCertSha256Hex = pin.trim().lowercase().replace(":", ""),
                trustLoopbackSelfSigned = trustSelfSigned,
            )
        }

        fun save(context: Context, config: CoreConfig) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PORT, config.port.coerceIn(1, 65535))
                .putString(KEY_CSRF, config.csrfToken.trim())
                .putString(KEY_CERT_PIN, config.pinnedCertSha256Hex.trim().lowercase().replace(":", ""))
                .putBoolean(KEY_TRUST_SELF_SIGNED, config.trustLoopbackSelfSigned)
                .apply()
        }
    }
}
