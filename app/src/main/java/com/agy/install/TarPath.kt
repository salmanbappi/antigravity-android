package com.agy.install

import android.text.TextUtils

/** Normalizes a tar entry name into a safe relative path (null = reject). */
object TarPath {
    @JvmStatic
    fun normalize(rawName: String?): String? {
        rawName ?: return null
        var name = rawName.replace('\\', '/')
        if (name.startsWith("/")) return null
        while (name.startsWith("./")) name = name.substring(2)
        if (name.isEmpty() || name == ".") return ""
        val parts = ArrayList<String>()
        for (part in name.split("/")) {
            if (part.isEmpty() || part == ".") continue
            if (part == "..") return null
            parts.add(part)
        }
        return TextUtils.join("/", parts)
    }
}
