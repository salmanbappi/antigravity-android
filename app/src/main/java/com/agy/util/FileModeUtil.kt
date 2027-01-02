package com.agy.util

import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.File

/** Applies unix modes/exec bits to extracted runtime files. */
object FileModeUtil {
    private const val TAG = "FileModeUtil"

    @JvmStatic
    fun recursiveSetReadableExecutable(dir: File) {
        val files = dir.listFiles()
        if (files == null) {
            Log.w(TAG, "makeBinExecutable: cannot list $dir")
            return
        }
        for (file in files) {
            if (file.isDirectory) {
                recursiveSetReadableExecutable(file)
                continue
            }
            file.setReadable(true, false)
            if (!file.setExecutable(true, false)) {
                Log.w(TAG, "setExecutable failed: $file")
            }
        }
    }

    @JvmStatic
    fun setExec(file: File?) {
        if (file == null || !file.exists()) return
        try {
            Os.chmod(file.absolutePath, 493) // 0755
        } catch (e: ErrnoException) {
            Log.w(TAG, "chmod failed $file: $e")
        }
        file.setReadable(true, false)
        if (!file.setExecutable(true, false)) {
            Log.w(TAG, "setExecutable failed: $file")
        }
    }

    @JvmStatic
    fun recursiveSetExec(dir: File) {
        val files = dir.listFiles()
        if (files == null) {
            Log.w(TAG, "cannot list $dir")
            return
        }
        for (file in files) {
            if (file.isDirectory) recursiveSetExec(file) else setExec(file)
        }
    }

    @JvmStatic
    fun applyMode(file: File, mode: Long) {
        try {
            Os.chmod(file.absolutePath, (mode and 511L).toInt()) // 0777
        } catch (e: ErrnoException) {
            Log.w(TAG, "chmod failed $file: $e")
        }
        val readable = (mode and 256L) != 0L // 0400
        val writable = (mode and 128L) != 0L // 0200
        val executable = (mode and 64L) != 0L || file.isDirectory // 0100
        file.setReadable(readable, false)
        file.setWritable(writable, false)
        file.setExecutable(executable, false)
    }

    @JvmStatic
    fun copyPermissions(src: File, dst: File) {
        try {
            val mode = Os.stat(src.absolutePath).st_mode and 511 // 0777
            Os.chmod(dst.absolutePath, mode)
        } catch (e: ErrnoException) {
            Log.w(TAG, "cannot stat/chmod mode between $src and $dst: $e")
        }
    }
}
