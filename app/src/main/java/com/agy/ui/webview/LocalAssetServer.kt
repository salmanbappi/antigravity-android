package com.agy.ui.webview

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import com.agy.core.WakeLockHolder
import com.agy.util.IoUtil
import com.agy.util.MimeTypes
import com.agy.util.TrustedCoreOrigin
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Collections

/**
 * Serves our extracted web assets from filesDir/web for loopback requests,
 * bypassing the core for static files. RPC/streaming endpoints are left alone.
 */
class LocalAssetServer @JvmOverloads constructor(context: Context? = null) {

    private class CachedAsset(
        val length: Long,
        val lastModified: Long,
        val mime: String,
        val encoding: String?,
        val headers: Map<String, String>,
        val bytes: ByteArray?
    )

    @Volatile
    private var cachedWebDir: File? = null

    @Volatile
    private var cachedCanonicalWeb: String? = null

    private val cacheLock = Any()
    private var cachedTotalBytes = 0
    private val assetCache = LinkedHashMap<String, CachedAsset>(32, 0.75f, true)

    init {
        initWebDir(context)
    }

    private fun initWebDir(context: Context?) {
        if (cachedCanonicalWeb != null || context == null) {
            return
        }
        synchronized(this) {
            if (cachedCanonicalWeb != null) {
                return
            }
            try {
                val dir = File(context.filesDir, "web")
                cachedWebDir = dir
                cachedCanonicalWeb = dir.canonicalPath
            } catch (_: Exception) {
            }
        }
    }

    fun intercept(context: Context, uri: Uri?, method: String?, enginePort: Int): WebResourceResponse? {
        if (uri == null || !"GET".equals(method, ignoreCase = true)) {
            return null
        }
        if (!TrustedCoreOrigin.matches(uri, enginePort)) {
            return null
        }
        val path = uri.path
        if (path.isNullOrEmpty() || path == "/") {
            return null
        }
        // Do not intercept RPC or streaming API endpoints; renew the active wake lease on API traffic
        if (path.startsWith("/exa.") || path.startsWith("/jetski.") ||
            path.contains("Service") || path.contains("connect-websocket")
        ) {
            WakeLockHolder.getShared().renewLeaseThrottled(
                context, WakeLockHolder.RPC_LEASE_MS, 5000L
            )
            return null
        }
        if (path.contains("..") || path.indexOf('\u0000') >= 0) {
            return null
        }
        initWebDir(context)
        val webDir = cachedWebDir ?: File(context.filesDir, "web")
        var canonicalWeb = cachedCanonicalWeb
        val relPath = if (path.startsWith("/")) path.substring(1) else path
        val target = File(webDir, relPath)
        if (!target.isFile || !target.canRead()) {
            return null
        }
        val len = target.length()
        val mtime = target.lastModified()

        val cached = getCached(relPath, len, mtime)
        if (cached != null) {
            return buildResponse(target, cached)
        }

        try {
            if (canonicalWeb == null) {
                canonicalWeb = webDir.canonicalPath
                cachedCanonicalWeb = canonicalWeb
            }
            val canonicalTarget = target.canonicalPath
            if (!canonicalTarget.startsWith(canonicalWeb + File.separator) &&
                canonicalTarget != canonicalWeb
            ) {
                return null
            }
        } catch (_: Exception) {
            return null
        }

        try {
            val mime = MimeTypes.getMimeType(target.name)
            val encoding = if (MimeTypes.isTextMime(mime)) "UTF-8" else null
            val headers = HashMap<String, String>(4).apply {
                put("Access-Control-Allow-Origin", "*")
                put("Cache-Control", "public, max-age=31536000, immutable")
                put("Content-Length", len.toString())
            }
            val immutableHeaders = Collections.unmodifiableMap(headers)

            var smallBytes: ByteArray? = null
            if (len in 1..MAX_CACHED_FILE_BYTES) {
                FileInputStream(target).use { fis ->
                    val raw = ByteArray(len.toInt())
                    val read = IoUtil.readFully(fis, raw)
                    if (read == raw.size) {
                        smallBytes = raw
                    }
                }
            }
            val entry = CachedAsset(len, mtime, mime, encoding, immutableHeaders, smallBytes)
            putCached(relPath, entry)
            return buildResponse(target, entry)
        } catch (e: Exception) {
            Log.w(TAG, "intercept failed for $path", e)
        }
        return null
    }

    private fun getCached(relPath: String, len: Long, mtime: Long): CachedAsset? {
        synchronized(cacheLock) {
            val entry = assetCache[relPath]
            if (entry != null && entry.length == len && entry.lastModified == mtime) {
                return entry
            }
            return null
        }
    }

    private fun putCached(relPath: String, entry: CachedAsset) {
        synchronized(cacheLock) {
            val prev = assetCache.remove(relPath)
            if (prev?.bytes != null) {
                cachedTotalBytes -= prev.bytes.size
            }
            if (entry.bytes != null) {
                while (assetCache.isNotEmpty() &&
                    (assetCache.size >= MAX_CACHED_ENTRIES ||
                        cachedTotalBytes + entry.bytes.size > MAX_CACHE_TOTAL_BYTES)
                ) {
                    val eldest = assetCache.entries.iterator().next()
                    val evicted = eldest.value
                    if (evicted.bytes != null) {
                        cachedTotalBytes -= evicted.bytes.size
                    }
                    assetCache.remove(eldest.key)
                }
                cachedTotalBytes += entry.bytes.size
            } else {
                while (assetCache.size >= MAX_CACHED_ENTRIES) {
                    val eldest = assetCache.entries.iterator().next()
                    val evicted = eldest.value
                    if (evicted.bytes != null) {
                        cachedTotalBytes -= evicted.bytes.size
                    }
                    assetCache.remove(eldest.key)
                }
            }
            assetCache[relPath] = entry
        }
    }

    companion object {
        private const val TAG = "WebViewHost"
        private const val MIN_BUF_BYTES = 4 * 1024
        private const val MAX_BUF_BYTES = 64 * 1024
        private const val MAX_CACHED_ENTRIES = 64
        private const val MAX_CACHED_FILE_BYTES = 128L * 1024L
        private const val MAX_CACHE_TOTAL_BYTES = 2 * 1024 * 1024

        private fun buildResponse(target: File, entry: CachedAsset): WebResourceResponse? {
            return try {
                val stream: InputStream = if (entry.bytes != null) {
                    ByteArrayInputStream(entry.bytes)
                } else {
                    val bufSize = minOf(MAX_BUF_BYTES.toLong(), maxOf(MIN_BUF_BYTES.toLong(), entry.length)).toInt()
                    BufferedInputStream(FileInputStream(target), bufSize)
                }
                WebResourceResponse(entry.mime, entry.encoding, 200, "OK", entry.headers, stream)
            } catch (_: Exception) {
                null
            }
        }
    }
}
