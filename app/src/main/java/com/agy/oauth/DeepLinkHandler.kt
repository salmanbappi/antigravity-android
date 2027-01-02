package com.agy.oauth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.agy.util.SensitiveDataRedactor

/**
 * Handles the `antigravity://auth-success` deep link delivered to MainActivity.
 * Returns true when the intent was the auth callback.
 */
object DeepLinkHandler {
    @JvmStatic
    fun getCallbackScheme(context: Context?): String {
        if (context != null) {
            try {
                val resId = context.resources.getIdentifier("oauth_scheme", "string", context.packageName)
                if (resId != 0) return context.getString(resId)
            } catch (_: Exception) {
            }
        }
        return OAuthConstants.CALLBACK_SCHEME
    }

    @JvmStatic
    fun handleDeepLink(activity: Activity?, intent: Intent?, onSuccess: Runnable?): Boolean {
        val data = intent?.data ?: return false
        activity ?: return false
        val expectedScheme = getCallbackScheme(activity)
        val host = data.host
        val hostOk = host == OAuthConstants.CALLBACK_HOST || host == OAuthConstants.CALLBACK_HOST_COMPAT
        if (!expectedScheme.equals(data.scheme, ignoreCase = true) || !hostOk) return false
        Log.i(
            OAuthConstants.TAG,
            "auth-success deep link received: ${SensitiveDataRedactor.safeUrl(data.toString())} tokenPresent=${OAuthTokenStore.hasToken(activity)}",
        )
        onSuccess?.run()
        return true
    }
}
