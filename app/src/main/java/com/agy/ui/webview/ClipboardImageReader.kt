package com.agy.ui.webview

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Reads pasted image URIs from Android's clipboard or soft-keyboard InputContentInfo,
 * downscales/compresses oversized images to keep WebView IPC lean, and encodes Base64.
 */
object ClipboardImageReader {

    private const val TAG = "ClipboardImageReader"
    private const val MAX_RAW_READ_BYTES = 16 * 1024 * 1024
    private const val TARGET_MAX_PAYLOAD_BYTES = 4 * 1024 * 1024
    private const val HARD_MAX_PAYLOAD_BYTES = 6 * 1024 * 1024
    private const val MAX_IMAGE_DIMENSION = 2048

    class ImageData(base64: String?, mimeType: String?, filename: String?) {
        @JvmField val base64: String = base64 ?: ""
        @JvmField val mimeType: String = mimeType ?: "image/png"
        @JvmField val filename: String = filename ?: "pasted_image.png"

        fun toJson(): JSONObject {
            return JSONObject().apply {
                try {
                    put("base64", base64)
                    put("mimeType", mimeType)
                    put("filename", filename)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Checks clipboard MIME metadata without reading clip content, so Android 12+
     * does not trigger a "pasted from clipboard" notification unless an image exists.
     */
    @JvmStatic
    fun hasClipboardImage(context: Context?): Boolean {
        if (context == null) {
            return false
        }
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm == null || !cm.hasPrimaryClip()) {
                return false
            }
            val desc = cm.primaryClipDescription
            findImageMime(desc) != null || (desc != null && desc.hasMimeType("image/*"))
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun readFromClipboard(context: Context?): ImageData? {
        if (context == null) {
            return null
        }
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm == null || !cm.hasPrimaryClip()) {
                return null
            }
            // Inspect ClipDescription before calling getPrimaryClip() to avoid
            // triggering Android 12+ clipboard access toasts on non-image clips.
            val desc = cm.primaryClipDescription
            var preferredMime = findImageMime(desc)
            if (preferredMime == null && (desc == null || !desc.hasMimeType("image/*"))) {
                return null
            }

            val clip = cm.primaryClip
            if (clip == null || clip.itemCount == 0) {
                return null
            }
            val item = clip.getItemAt(0)
            val uri = item?.uri ?: return null
            if (preferredMime == null) {
                preferredMime = findImageMime(clip.description)
            }
            val resolved = resolveMimeType(context, uri, preferredMime)
            if (!resolved.lowercase(Locale.US).startsWith("image/")) {
                return null
            }
            readFromUri(context, uri, resolved)
        } catch (t: Throwable) {
            Log.w(TAG, "readFromClipboard failed: ${t.message}")
            null
        }
    }

    @JvmStatic
    fun readFromUri(context: Context?, uri: Uri?, preferredMime: String?): ImageData? {
        if (context == null || uri == null) {
            return null
        }
        val cr = context.contentResolver ?: return null
        var mime = resolveMimeType(context, uri, preferredMime)
        return try {
            val input = cr.openInputStream(uri) ?: return null
            var bytes = input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var total = 0
                var n: Int
                while (stream.read(buf).also { n = it } != -1) {
                    total += n
                    if (total > MAX_RAW_READ_BYTES) {
                        Log.w(TAG, "pasted image exceeds 16 MiB read limit; ignoring")
                        return null
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            if (bytes.isEmpty()) {
                return null
            }

            if (bytes.size > TARGET_MAX_PAYLOAD_BYTES) {
                if ("image/gif".equals(mime, ignoreCase = true)) {
                    if (bytes.size > HARD_MAX_PAYLOAD_BYTES) {
                        Log.w(TAG, "GIF exceeds 6 MiB payload limit; ignoring")
                        return null
                    }
                } else {
                    val scaled = downscaleAndCompress(bytes, mime)
                    if (scaled == null || scaled.bytes.size > HARD_MAX_PAYLOAD_BYTES) {
                        Log.w(TAG, "oversized image could not be compressed under 6 MiB; ignoring")
                        return null
                    }
                    bytes = scaled.bytes
                    mime = scaled.mimeType
                }
            }

            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val filename = "pasted_image_${System.currentTimeMillis()}${extensionForMime(mime)}"
            ImageData(base64, mime, filename)
        } catch (t: Throwable) {
            Log.w(TAG, "readFromUri failed: ${t.message}")
            null
        }
    }

    private class ScaledResult(val bytes: ByteArray, val mimeType: String)

    private fun downscaleAndCompress(raw: ByteArray, origMime: String): ScaledResult? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while ((maxDim / sample) > MAX_IMAGE_DIMENSION) {
            sample *= 2
        }

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null

        try {
            val w = bmp.width
            val h = bmp.height
            val longest = maxOf(w, h)
            if (longest > MAX_IMAGE_DIMENSION) {
                val scale = MAX_IMAGE_DIMENSION.toFloat() / longest.toFloat()
                val nw = maxOf(1, Math.round(w * scale))
                val nh = maxOf(1, Math.round(h * scale))
                val resized = Bitmap.createScaledBitmap(bmp, nw, nh, true)
                if (resized !== bmp) {
                    bmp.recycle()
                    bmp = resized
                }
            }

            val keepAlpha = bmp.hasAlpha() &&
                ("image/png".equals(origMime, ignoreCase = true) ||
                    "image/webp".equals(origMime, ignoreCase = true))
            if (keepAlpha) {
                val pngOut = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
                val pngBytes = pngOut.toByteArray()
                if (pngBytes.size <= TARGET_MAX_PAYLOAD_BYTES) {
                    return ScaledResult(pngBytes, "image/png")
                }
            }

            val qualities = intArrayOf(88, 76, 64, 52)
            for (q in qualities) {
                val jpgOut = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, q, jpgOut)
                val jpgBytes = jpgOut.toByteArray()
                if (jpgBytes.size <= TARGET_MAX_PAYLOAD_BYTES || q == qualities.last()) {
                    return ScaledResult(jpgBytes, "image/jpeg")
                }
            }
            return null
        } finally {
            bmp.recycle()
        }
    }

    private fun findImageMime(desc: ClipDescription?): String? {
        if (desc == null) {
            return null
        }
        for (i in 0 until desc.mimeTypeCount) {
            val m = desc.getMimeType(i)
            if (m != null) {
                val low = m.trim().lowercase(Locale.US)
                if (low.startsWith("image/") && low != "image/*") {
                    return low
                }
            }
        }
        return null
    }

    private fun resolveMimeType(context: Context, uri: Uri, preferredMime: String?): String {
        if (preferredMime != null) {
            val low = preferredMime.trim().lowercase(Locale.US)
            if (low.startsWith("image/") && low != "image/*") {
                return low
            }
        }
        try {
            val type = context.contentResolver?.getType(uri)
            if (type != null) {
                val low = type.trim().lowercase(Locale.US)
                if (low.startsWith("image/") && low != "image/*") {
                    return low
                }
            }
        } catch (_: Throwable) {
        }
        return "image/png"
    }

    private fun extensionForMime(mime: String?): String {
        if (mime == null) {
            return ".png"
        }
        val low = mime.lowercase(Locale.US)
        return when {
            low.contains("jpeg") || low.contains("jpg") -> ".jpg"
            low.contains("webp") -> ".webp"
            low.contains("gif") -> ".gif"
            else -> ".png"
        }
    }
}
