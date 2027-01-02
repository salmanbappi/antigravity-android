package com.agy.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.agy.oauth.GoogleOAuthUrlRewriter
import java.io.File

/** Universal dispatcher for opening web links, documents, local files, and folders. */
object UriDispatcher {
    private const val TAG = "UriDispatcher"

    @JvmStatic
    fun open(context: Context?, uriOrPath: String?): Boolean {
        if (context == null || uriOrPath == null || uriOrPath.trim().isEmpty()) return false
        val target = uriOrPath.trim()

        // 1. Web links: http://, https://
        if (target.startsWith("http://") || target.startsWith("https://")) {
            if (target.contains("googleapis.com/oauth2/v2/userinfo") ||
                target.contains("googleapis.com/auth") ||
                target.contains("daily-cloudcode-pa.googleapis.com")
            ) {
                return false
            }
            val effectiveUrl = GoogleOAuthUrlRewriter.ensureAccountChooser(target)
            return try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(effectiveUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
                }
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open web uri: $target", e)
                false
            }
        }

        // 2. Local files & directories: file:// or /storage/...
        val targetFile: File? = when {
            target.startsWith("file://") -> try {
                Uri.parse(target).path?.let { File(it) }
            } catch (_: Exception) {
                null
            }
            target.startsWith("/") -> File(target)
            else -> null
        }

        if (targetFile != null) {
            if (targetFile.isDirectory) return openDirectory(context, targetFile)
            if (targetFile.isFile) return openFile(context, targetFile)
        }

        // 3. Generic URIs (content://, mailto:, etc.)
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open generic uri: $target", e)
            false
        }
    }

    @JvmStatic
    fun openDirectory(context: Context, dir: File): Boolean {
        return try {
            val contentUri = AppFileProvider.getUriForFile(context, dir)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "vnd.android.document/directory")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            try {
                val fallback = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.fromFile(dir), "resource/folder")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            } catch (e2: Exception) {
                Log.w(TAG, "Cannot open directory: $dir", e2)
                false
            }
        }
    }

    @JvmStatic
    fun openFile(context: Context, file: File): Boolean {
        return try {
            val contentUri = AppFileProvider.getUriForFile(context, file)
            val mime = context.contentResolver.getType(contentUri) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, mime)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open file: $file", e)
            false
        }
    }
}
