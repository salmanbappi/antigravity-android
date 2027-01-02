package com.agy.util

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Lightweight, zero-dependency ContentProvider for sharing files securely
 * with external applications via `content://` URIs.
 */
open class AppFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = getFileForUri(uri)
        if (!file.exists()) {
            throw FileNotFoundException("File not found: ${file.absolutePath}")
        }
        val fileMode = when {
            mode.equals("w", ignoreCase = true) || mode.equals("wt", ignoreCase = true) ->
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE
            mode.equals("rw", ignoreCase = true) || mode.equals("rwt", ignoreCase = true) ->
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(file, fileMode)
    }

    override fun getType(uri: Uri): String {
        val file = getFileForUri(uri)
        if (file.isDirectory) return "vnd.android.document/directory"
        val name = file.name
        val lastDot = name.lastIndexOf('.')
        if (lastDot >= 0) {
            val extension = name.substring(lastDot + 1).lowercase()
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
        }
        return "application/octet-stream"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = getFileForUri(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = cursor.newRow()
        for (col in cols) {
            when (col) {
                OpenableColumns.DISPLAY_NAME -> row.add(file.name)
                OpenableColumns.SIZE -> row.add(file.length())
                else -> row.add(null)
            }
        }
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private fun getFileForUri(uri: Uri): File {
        val path = uri.path ?: throw IllegalArgumentException("Invalid URI: $uri")
        val file = File(path)
        return try {
            val canonical = file.canonicalPath
            val ctx = context
            if (ctx != null) {
                val appDataDir = ctx.applicationInfo?.dataDir?.let { File(it) }
                val allowedDirs = arrayOf(
                    ctx.filesDir,
                    ctx.cacheDir,
                    appDataDir,
                    Environment.getExternalStorageDirectory(),
                    ctx.getExternalFilesDir(null),
                    ctx.externalCacheDir,
                )
                val isAllowed = allowedDirs.any { dir ->
                    if (dir == null) false
                    else {
                        val allowedDir = dir.canonicalPath
                        canonical == allowedDir || canonical.startsWith(allowedDir + File.separator)
                    }
                }
                if (!isAllowed) {
                    throw SecurityException("Path traversal attempt or unauthorized path: $canonical")
                }
            }
            File(canonical)
        } catch (e: IOException) {
            throw IllegalArgumentException("Failed to resolve canonical path: $path", e)
        }
    }

    companion object {
        @JvmStatic
        fun getUriForFile(context: Context, file: File): Uri {
            val authority = "${context.packageName}.fileprovider"
            return Uri.Builder()
                .scheme("content")
                .authority(authority)
                .path(file.absolutePath)
                .build()
        }
    }
}
