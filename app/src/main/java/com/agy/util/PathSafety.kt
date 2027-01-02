package com.agy.util

import java.io.File
import java.io.IOException

/** Canonical-path containment checks. */
object PathSafety {
    @JvmStatic
    @Throws(IOException::class)
    fun isInside(root: File, file: File): Boolean {
        val rootPath = root.canonicalPath
        val filePath = file.canonicalPath
        return filePath == rootPath || filePath.startsWith(rootPath + File.separator)
    }
}
