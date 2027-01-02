package com.agy.shell

import android.content.Context
import java.io.File

/** Locates the bundled rish binary. */
class RishLocator(context: Context) {
    private val appContext: Context = context.applicationContext

    fun rishBinary(): File {
        val files = appContext.filesDir
        val candidates = arrayOf(
            File(files, "runtime/bin/rish"),
            File(files, "usr/bin/rish"),
            File(files, "bin/rish"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates[0]
    }

    fun hasDex(): Boolean {
        val files = appContext.filesDir
        val rishDir = rishBinary().parentFile
        val candidates = arrayOf(
            rishDir?.let { File(it, "rish_shizuku.dex") },
            rishDir?.let { File(it, "../share/rish/rish_shizuku.dex") },
            File(files, "runtime/bin/rish_shizuku.dex"),
            File(files, "usr/share/rish/rish_shizuku.dex"),
            File(files, "usr/bin/rish_shizuku.dex"),
            File(files, "bin/rish_shizuku.dex"),
        )
        return candidates.any { it != null && it.isFile && it.length() > 0 }
    }
}
