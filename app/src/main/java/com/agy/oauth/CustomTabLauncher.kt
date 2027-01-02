package com.agy.oauth

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import com.agy.ui.MainActivity
import com.agy.util.SensitiveDataRedactor

/** Opens URLs and OAuth flows in the user's external web browser. */
class CustomTabLauncher {
    fun openInBrowser(context: Context?, url: String?): Boolean {
        if (context == null || url == null || url.trim().isEmpty()) return false
        val trimmedUrl = url.trim()
        val effectiveUrl = GoogleOAuthUrlRewriter.ensureAccountChooser(trimmedUrl) ?: trimmedUrl
        if (effectiveUrl != trimmedUrl) {
            Log.i(TAG, "rewrote Google OAuth URL to force account chooser")
        }
        val uri = try {
            Uri.parse(effectiveUrl)
        } catch (e: Exception) {
            Log.e(TAG, "bad url: ${SensitiveDataRedactor.safeUrl(effectiveUrl)}", e)
            return false
        }
        val scheme = uri.scheme
        if ((!"http".equals(scheme, ignoreCase = true) && !"https".equals(scheme, ignoreCase = true)) ||
            uri.host.isNullOrEmpty() || uri.userInfo != null
        ) {
            Log.w(TAG, "refusing non-web or credential-bearing URL: ${SensitiveDataRedactor.safeUrl(uri.toString())}")
            return false
        }
        val target: Context = MainActivity.activeActivity ?: context
        return doOpen(target, uri)
    }

    private fun doOpen(context: Context, uri: Uri): Boolean {
        val defaultPkg = resolveDefaultBrowserPackage(context)
        if (defaultPkg != null) {
            val view = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage(defaultPkg)
            }
            try {
                context.startActivity(view)
                Log.i(TAG, "opened external browser pkg=$defaultPkg url=${SensitiveDataRedactor.safeUrl(uri.toString())}")
                return true
            } catch (e: Exception) {
                Log.w(TAG, "failed to launch default browser pkg=$defaultPkg: ${e.message}")
            }
        }
        val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            val chooser = Intent.createChooser(fallback, "Open in browser").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            Log.i(TAG, "opened chooser for url=${SensitiveDataRedactor.safeUrl(uri.toString())}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "browser chooser launch failed for url: ${SensitiveDataRedactor.safeUrl(uri.toString())}", e)
            false
        }
    }

    companion object {
        private const val TAG = OAuthConstants.TAG

        @JvmStatic
        fun resolveDefaultBrowserPackage(context: Context?): String? {
            context ?: return null
            val pm = context.packageManager ?: return null
            val testIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            try {
                val defaultResolve = pm.resolveActivity(testIntent, PackageManager.MATCH_DEFAULT_ONLY)
                val pkg = defaultResolve?.activityInfo?.packageName
                if (isRealBrowserPackage(pkg)) return pkg
            } catch (t: Throwable) {
                Log.w(TAG, "resolveActivity failed: ${t.message}")
            }
            return null
        }

        private fun isRealBrowserPackage(pkg: String?): Boolean {
            if (pkg.isNullOrEmpty()) return false
            return pkg != "android" &&
                pkg != "com.android.internal.app.ResolverActivity" &&
                pkg != "com.android.internal.app.ChooserActivity" &&
                pkg != "com.google.android.gms" &&
                pkg != "com.google.android.googlequicksearchbox"
        }
    }
}
