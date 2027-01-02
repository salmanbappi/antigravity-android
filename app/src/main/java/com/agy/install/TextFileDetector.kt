package com.agy.install

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/** Detects text files (no NUL, not ELF) and symlinks. */
object TextFileDetector {
    @JvmStatic
    fun isTextFile(data: ByteArray): Boolean {
        if (data.size >= 4 &&
            data[0] == 0x7f.toByte() &&
            data[1] == 'E'.code.toByte() &&
            data[2] == 'L'.code.toByte() &&
            data[3] == 'F'.code.toByte()
        ) {
            return false
        }
        return data.none { it == 0.toByte() }
    }

    @JvmStatic
    fun isSymlink(file: File): Boolean = try {
        OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)
    } catch (_: ErrnoException) {
        false
    }
}
