package com.agy.util

import android.net.Uri

/** Exact origin for the embedded core UI; a loopback hostname alone is not trusted. */
object TrustedCoreOrigin {
    @JvmStatic
    fun matches(uri: Uri?, expectedPort: Int): Boolean =
        uri != null &&
            "https".equals(uri.scheme, ignoreCase = true) &&
            uri.host == "127.0.0.1" &&
            uri.userInfo == null &&
            uri.port == expectedPort
}
