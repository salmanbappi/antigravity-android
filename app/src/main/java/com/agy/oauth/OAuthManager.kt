package com.agy.oauth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.agy.util.SensitiveDataRedactor
import java.io.File

/** OAuth is delegated to an external browser (Google blocks WebView login). */
class OAuthManager {
    private val matcher = AuthUrlMatcher()
    private val launcher = CustomTabLauncher()

    fun isAuthUrl(url: String?): Boolean = matcher.isAuthUrl(url)

    fun intercept(context: Context?, url: String?): Boolean {
        val auth = matcher.isAuthUrl(url)
        Log.i(OAuthConstants.TAG, "intercept isAuthUrl=$auth url=${SensitiveDataRedactor.safeUrl(url)}")
        if (!auth) return false
        Log.i(OAuthConstants.TAG, "isAuthUrl matched -> external browser: ${SensitiveDataRedactor.safeUrl(url)}")
        return launcher.openInBrowser(context, url)
    }

    fun openInBrowser(context: Context?, url: String?): Boolean = launcher.openInBrowser(context, url)

    fun handleDeepLink(activity: Activity?, intent: Intent?, onSuccess: Runnable?): Boolean =
        DeepLinkHandler.handleDeepLink(activity, intent, onSuccess)

    companion object {
        @JvmStatic
        fun tokenFile(context: Context?): File? = OAuthTokenStore.tokenFile(context)

        @JvmStatic
        fun hasToken(context: Context?): Boolean = OAuthTokenStore.hasToken(context)

        @JvmStatic
        fun getCallbackScheme(context: Context?): String = DeepLinkHandler.getCallbackScheme(context)
    }
}
