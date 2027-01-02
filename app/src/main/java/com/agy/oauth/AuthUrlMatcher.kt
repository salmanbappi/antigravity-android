package com.agy.oauth

import android.net.Uri
import java.util.Locale

/** Recognizes the URLs that must leave the WebView for the system browser. */
class AuthUrlMatcher {
    fun isAuthUrl(url: String?): Boolean {
        url ?: return false
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme ?: return false
        if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
            return false
        }
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host == "accounts.google.com" ||
            host.endsWith(".accounts.google.com") ||
            host == "accounts.googleusercontent.com" ||
            host == "oauth2.googleapis.com"
        ) {
            return true
        }
        val path = uri.path ?: ""
        if ((host == "google.com" || host.endsWith(".google.com")) && path.contains("/o/oauth2")) {
            return true
        }
        if ((host == "antigravity.google" || host.endsWith(".antigravity.google")) && path.contains("/auth")) {
            return true
        }
        return false
    }
}
