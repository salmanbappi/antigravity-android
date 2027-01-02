package com.agy.ui.download

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import com.agy.runtime.RuntimeConfig
import com.agy.util.PathSafety
import com.agy.util.SensitiveDataRedactor
import com.agy.util.TrustedCoreOrigin
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Handles file downloads initiated from the WebView with explicit runtime storage permission checks.
 */
object FileDownloader {

    private const val TAG = "FileDownloader"
    private const val MAX_BLOB_BYTES = 64 * 1024 * 1024
    private const val PENDING_BLOB_PREFIX = "agy_pending_blob_"
    private const val PENDING_BLOB_SUFFIX = ".tmp"
    const val REQUEST_STORAGE_DOWNLOAD = 2001

    class DownloadTask(
        @JvmField val url: String?,
        @JvmField val userAgent: String?,
        @JvmField val contentDisposition: String?,
        @JvmField val mimeType: String?,
        @JvmField val contentLength: Long,
        @JvmField val pendingBlobFile: File? // spilled temp file if blob download waits for permission
    )

    private val lock = Any()
    private var pendingTask: DownloadTask? = null

    /** Releases any pending download task and deletes spilled temp blob files. */
    @JvmStatic
    fun clearPendingTask() {
        synchronized(lock) {
            val task = pendingTask
            if (task != null) {
                task.pendingBlobFile?.let { file ->
                    try {
                        file.delete()
                    } catch (_: Throwable) {
                    }
                }
                pendingTask = null
            }
        }
    }

    /** Sweeps orphaned pending blob temp files from cacheDir (e.g. after process kill). */
    @JvmStatic
    fun pruneStalePendingBlobsAsync(context: Context?) {
        if (context == null) {
            return
        }
        val appCtx = context.applicationContext
        Thread({
            try {
                val cacheDir = appCtx.cacheDir
                if (cacheDir == null || !cacheDir.isDirectory) {
                    return@Thread
                }
                val activeBlob = synchronized(lock) { pendingTask?.pendingBlobFile }
                val activeName = activeBlob?.name
                val files = cacheDir.listFiles() ?: return@Thread
                for (f in files) {
                    if (f != null && f.isFile) {
                        val name = f.name
                        if (name.startsWith(PENDING_BLOB_PREFIX) &&
                            name.endsWith(PENDING_BLOB_SUFFIX) &&
                            name != activeName
                        ) {
                            if (!f.delete()) {
                                Log.d(TAG, "could not delete stale blob temp: $name")
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }, "BlobCacheCleanup").apply {
            isDaemon = true
            start()
        }
    }

    @JvmStatic
    fun hasStoragePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    @JvmStatic
    fun requestStoragePermission(activity: Activity, task: DownloadTask) {
        synchronized(lock) {
            clearPendingTask()
            pendingTask = task
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Toast.makeText(activity, "Storage permission is required to download files", Toast.LENGTH_SHORT).show()
                activity.requestPermissions(
                    arrayOf(
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ),
                    REQUEST_STORAGE_DOWNLOAD
                )
            } else {
                val runNow = pendingTask
                pendingTask = null
                executeTask(activity, null, runNow)
            }
        }
    }

    @JvmStatic
    fun onPermissionResult(activity: Activity, webView: WebView?, requestCode: Int, grantResults: IntArray?) {
        if (requestCode != REQUEST_STORAGE_DOWNLOAD) {
            return
        }
        val granted = grantResults != null && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        val task = synchronized(lock) {
            val t = pendingTask
            pendingTask = null
            t
        }
        if (granted) {
            if (task != null) {
                executeTask(activity, webView, task)
            }
        } else {
            task?.pendingBlobFile?.let { file ->
                try {
                    file.delete()
                } catch (_: Throwable) {
                }
            }
            Toast.makeText(activity, "Storage permission denied", Toast.LENGTH_LONG).show()
        }
    }

    @JvmStatic
    fun handleDownload(
        activity: Activity,
        webView: WebView?,
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long
    ) {
        val task = DownloadTask(url, userAgent, contentDisposition, mimeType, contentLength, null)
        if (!hasStoragePermission(activity)) {
            requestStoragePermission(activity, task)
        } else {
            executeTask(activity, webView, task)
        }
    }

    @JvmStatic
    fun handleBlobData(activity: Activity, base64Data: String?, filename: String?, mimeType: String?) {
        if (hasStoragePermission(activity)) {
            saveBase64ToDownloads(activity, base64Data, filename, mimeType)
            return
        }
        val tempBlob = spillBase64ToCache(activity, base64Data)
        if (tempBlob == null) {
            Toast.makeText(activity, "Failed to prepare file for download", Toast.LENGTH_SHORT).show()
            return
        }
        val task = DownloadTask(null, null, filename, mimeType, 0, tempBlob)
        requestStoragePermission(activity, task)
    }

    private fun spillBase64ToCache(context: Context?, dataUrlOrBase64: String?): File? {
        if (context == null || dataUrlOrBase64 == null) {
            return null
        }
        return try {
            var base64 = dataUrlOrBase64
            val comma = base64.indexOf(',')
            if (comma >= 0) {
                base64 = base64.substring(comma + 1)
            }
            val estimatedBytes = (base64.length.toLong() * 3L) / 4L
            if (estimatedBytes > MAX_BLOB_BYTES) {
                throw IOException("blob exceeds the 64 MiB download limit")
            }
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val cacheDir = context.cacheDir
            val temp = File(cacheDir, PENDING_BLOB_PREFIX + System.currentTimeMillis() + PENDING_BLOB_SUFFIX)
            FileOutputStream(temp).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            temp
        } catch (e: Exception) {
            Log.e(TAG, "Failed to spill pending blob to cache", e)
            null
        }
    }

    private fun saveTempBlobToDownloads(
        context: Context,
        tempFile: File,
        filename: String?,
        mimeType: String?
    ) {
        Thread {
            try {
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists() && !downloadsDir.mkdirs() && !downloadsDir.isDirectory) {
                    throw IOException("cannot create Downloads directory")
                }
                var name = safeFileName(filename)
                if (name.isEmpty()) {
                    name = "download_" + System.currentTimeMillis()
                }
                val target = getSafeUniqueFile(downloadsDir, name)
                FileInputStream(tempFile).use { input ->
                    FileOutputStream(target).use { out ->
                        val buf = ByteArray(16384)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                }
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Saved to Downloads: ${target.name}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to move spilled blob to Downloads", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Failed to save file: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                try {
                    tempFile.delete()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }

    private fun executeTask(activity: Activity?, webView: WebView?, task: DownloadTask?) {
        if (task == null || activity == null) {
            return
        }

        // Case 1: Spilled temp blob file
        if (task.pendingBlobFile != null) {
            saveTempBlobToDownloads(activity, task.pendingBlobFile, task.contentDisposition, task.mimeType)
            return
        }

        if (task.url == null || task.url.trim().isEmpty()) {
            return
        }

        val rawUrl = task.url.trim()

        // Case 2: blob: URL -> extract data via JS in WebView
        if (rawUrl.startsWith("blob:") || rawUrl.startsWith("data:")) {
            if (webView != null) {
                val safeName = URLUtil.guessFileName(rawUrl, task.contentDisposition, task.mimeType)
                extractBlobViaJs(webView, rawUrl, safeName, task.mimeType)
            } else {
                Toast.makeText(activity, "Cannot download blob without WebView", Toast.LENGTH_SHORT).show()
            }
            return
        }

        // Case 3: exact HTTPS core origin -> direct download to avoid DownloadManager
        // TLS errors. Other loopback ports are not treated as trusted core endpoints.
        val uri = Uri.parse(rawUrl)
        val scheme = uri.scheme
        if (!("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) ||
            uri.host == null || uri.host!!.isEmpty() ||
            uri.userInfo != null
        ) {
            Log.w(TAG, "refusing non-web or credential-bearing download URL")
            Toast.makeText(activity, "Invalid download URL", Toast.LENGTH_SHORT).show()
            return
        }
        if (TrustedCoreOrigin.matches(uri, RuntimeConfig.httpsPort(activity))) {
            downloadDirect(activity, rawUrl, task.contentDisposition, task.mimeType)
            return
        }

        // Case 4: Standard HTTP / HTTPS -> enqueue in system DownloadManager
        try {
            val request = DownloadManager.Request(uri)
            if (!task.mimeType.isNullOrEmpty()) {
                request.setMimeType(task.mimeType)
            }
            var fileName = safeFileName(
                URLUtil.guessFileName(rawUrl, task.contentDisposition, task.mimeType)
            )
            if (fileName.isEmpty()) {
                fileName = "download_" + System.currentTimeMillis()
            }
            request.setTitle(fileName)
            request.setDescription("Downloading file")
            request.allowScanningByMediaScanner()
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)

            if (!task.userAgent.isNullOrEmpty()) {
                request.addRequestHeader("User-Agent", task.userAgent)
            }
            val cookies = CookieManager.getInstance().getCookie(rawUrl)
            if (!cookies.isNullOrEmpty()) {
                request.addRequestHeader("Cookie", cookies)
            }

            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (dm != null) {
                dm.enqueue(request)
                Toast.makeText(activity, "Downloading: $fileName", Toast.LENGTH_SHORT).show()
                Log.i(TAG, "Download enqueued: $fileName url=${SensitiveDataRedactor.safeUrl(rawUrl)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "DownloadManager failed, falling back to direct download: ${e.message}")
            downloadDirect(activity, rawUrl, task.contentDisposition, task.mimeType)
        }
    }

    private fun extractBlobViaJs(webView: WebView, blobUrl: String?, filename: String?, mimeType: String?) {
        val js = "(function(blobUrl, filename, mimeType) {" +
            "  try {" +
            "    var xhr = new XMLHttpRequest();" +
            "    xhr.open('GET', blobUrl, true);" +
            "    xhr.responseType = 'blob';" +
            "    xhr.onload = function() {" +
            "      if (xhr.status === 200 || xhr.status === 0) {" +
            "        var reader = new FileReader();" +
            "        reader.onloadend = function() {" +
            "          if (typeof window.__agCallNative__ === 'function') {" +
            "            window.__agCallNative__('saveBlob', reader.result, filename, mimeType);" +
            "          }" +
            "        };" +
            "        reader.readAsDataURL(xhr.response);" +
            "      }" +
            "    };" +
            "    xhr.send();" +
            "  } catch(e) {" +
            "    console.error('Failed to extract blob', e);" +
            "  }" +
            "})(" + JSONObject.quote(blobUrl ?: "") + "," +
            JSONObject.quote(filename ?: "") + "," +
            JSONObject.quote(mimeType ?: "") + ");"
        webView.evaluateJavascript(js, null)
    }

    @JvmStatic
    fun saveBase64ToDownloads(
        context: Context,
        dataUrlOrBase64: String?,
        filename: String?,
        mimeType: String?
    ) {
        Thread {
            try {
                var base64 = dataUrlOrBase64 ?: throw IOException("empty blob data")
                val comma = base64.indexOf(',')
                if (comma >= 0) {
                    base64 = base64.substring(comma + 1)
                }
                val estimatedBytes = (base64.length.toLong() * 3L) / 4L
                if (estimatedBytes > MAX_BLOB_BYTES) {
                    throw IOException("blob exceeds the 64 MiB download limit")
                }
                val bytes = Base64.decode(base64, Base64.DEFAULT)

                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists() && !downloadsDir.mkdirs() && !downloadsDir.isDirectory) {
                    throw IOException("cannot create Downloads directory")
                }

                var name = safeFileName(filename)
                if (name.isEmpty()) {
                    name = "download_" + System.currentTimeMillis()
                }
                val target = getSafeUniqueFile(downloadsDir, name)

                FileOutputStream(target).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                }

                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Saved to Downloads: ${target.name}", Toast.LENGTH_LONG).show()
                }
                Log.i(TAG, "Blob saved to: ${target.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save blob", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Failed to save file: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun downloadDirect(
        activity: Activity,
        fileUrl: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        Thread {
            try {
                val u = URL(fileUrl)
                val conn = u.openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 Antigravity")
                conn.connect()

                if (conn.responseCode >= 400) {
                    throw RuntimeException("HTTP ${conn.responseCode}")
                }

                var disp = conn.getHeaderField("Content-Disposition")
                if (disp.isNullOrEmpty()) {
                    disp = contentDisposition
                }
                var type = conn.contentType
                if (type.isNullOrEmpty()) {
                    type = mimeType
                }

                var fileName = safeFileName(URLUtil.guessFileName(fileUrl, disp, type))
                if (fileName.isEmpty()) {
                    fileName = "download_" + System.currentTimeMillis()
                }
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists() && !downloadsDir.mkdirs() && !downloadsDir.isDirectory) {
                    throw IOException("cannot create Downloads directory")
                }

                val target = getSafeUniqueFile(downloadsDir, fileName)

                conn.inputStream.use { input ->
                    FileOutputStream(target).use { out ->
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                }

                MediaScannerConnection.scanFile(activity, arrayOf(target.absolutePath), null, null)

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(activity, "Saved to Downloads: ${target.name}", Toast.LENGTH_LONG).show()
                }
                Log.i(TAG, "Direct download saved: ${target.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "Direct download failed", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(activity, "Download failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun safeFileName(filename: String?): String {
        if (filename == null) {
            return ""
        }
        var name = filename.trim().replace('\\', '/')
        val slash = name.lastIndexOf('/')
        if (slash >= 0) {
            name = name.substring(slash + 1)
        }
        val clean = StringBuilder(minOf(name.length, 180))
        var i = 0
        while (i < name.length && clean.length < 180) {
            val ch = name[i]
            if (ch < '\u0020' || ch == '\u007f') {
                clean.append('_')
            } else if (ch != '/' && ch != '\\') {
                clean.append(ch)
            }
            i++
        }
        name = clean.toString().trim()
        return if (name == "." || name == "..") "" else name
    }

    @Throws(IOException::class)
    private fun getSafeUniqueFile(downloadsDir: File, requestedName: String?): File {
        val root = downloadsDir.canonicalFile
        val name = safeFileName(requestedName)
        if (name.isEmpty()) {
            throw IOException("invalid download filename")
        }
        val target = File(root, name).canonicalFile
        if (target == root || !PathSafety.isInside(root, target)) {
            throw IOException("download path escaped Downloads directory")
        }
        val unique = getUniqueFile(target)
        if (unique == root || !PathSafety.isInside(root, unique)) {
            throw IOException("download path escaped Downloads directory")
        }
        return unique
    }

    private fun getUniqueFile(file: File): File {
        if (!file.exists()) {
            return file
        }
        val parent = file.parent
        val name = file.name
        var base = name
        var ext = ""
        val dot = name.lastIndexOf('.')
        if (dot > 0) {
            base = name.substring(0, dot)
            ext = name.substring(dot)
        }
        var current = file
        var count = 1
        while (current.exists()) {
            current = File(parent, "$base ($count)$ext")
            count++
        }
        return current
    }
}
