package com.agy.oauth

import com.agy.BuildConfig

/** OAuth/Custom-Tab constants, inlined (no androidx.browser dependency). */
object OAuthConstants {
    const val TAG = "OAuthManager"
    const val CHROME_PACKAGE = "com.android.chrome"

    const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"
    const val EXTRA_TOOLBAR_COLOR = "android.support.customtabs.extra.TOOLBAR_COLOR"
    const val EXTRA_APP_ID = "com.android.browser.application_id"
    const val TOOLBAR_COLOR_DARK = 0xFF101010.toInt()

    @JvmField val CALLBACK_SCHEME: String = BuildConfig.OAUTH_SCHEME
    const val CALLBACK_HOST = "oauth-success"
    const val CALLBACK_HOST_COMPAT = "auth-success"

    const val TOKEN_DIR = ".gemini"
    const val TOKEN_NAME = "jetski-standalone-oauth-token"
}
