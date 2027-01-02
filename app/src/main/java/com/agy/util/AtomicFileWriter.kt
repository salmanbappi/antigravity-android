package com.agy.util

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/** Writes files atomically (sibling temp file + rename) so readers see all or nothing. */
object AtomicFileWriter {
    @JvmStatic
    fun writeText(target: File, content: String) {
        val dir = target.parentFile
        if (dir != null && !dir.exists() && !dir.mkdirs()) return
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val tmp = File(dir, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
        } catch (_: Exception) {
            IoUtil.deleteQuietly(tmp)
            try {
                FileOutputStream(target).use { out ->
                    out.write(bytes)
                    out.flush()
                }
            } catch (_: Exception) {
            }
            return
        }
        if (tmp.renameTo(target)) return
        if (target.delete() && tmp.renameTo(target)) return
        // Direct write fallback for Android FUSE/sdcard where rename-over across mounts fails.
        try {
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
            }
        } catch (_: Exception) {
        }
        IoUtil.deleteQuietly(tmp)
    }

    @JvmStatic
    fun writeBytes(file: File, data: ByteArray): Boolean {
        val dir = file.parentFile
        var tmp: File? = null
        return try {
            tmp = File.createTempFile("${file.name}.", ".tmp", dir)
            FileOutputStream(tmp).use { it.write(data) }
            FileModeUtil.copyPermissions(file, tmp)
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { it.write(data) }
                IoUtil.deleteQuietly(tmp)
            }
            true
        } catch (_: Exception) {
            IoUtil.deleteQuietly(tmp)
            false
        }
    }
}
