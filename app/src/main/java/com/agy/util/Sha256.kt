package com.agy.util

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 of a file or stream, lower-case hex. */
object Sha256 {
    @JvmStatic
    @Throws(Exception::class)
    fun of(file: File): String = FileInputStream(file).use { of(it) }

    @JvmStatic
    @Throws(Exception::class)
    fun of(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var read: Int
        while (input.read(buffer).also { read = it } > 0) {
            digest.update(buffer, 0, read)
        }
        val hash = digest.digest()
        val sb = StringBuilder(hash.size * 2)
        for (b in hash) {
            val v = b.toInt()
            sb.append(Character.forDigit((v ushr 4) and 0xF, 16))
            sb.append(Character.forDigit(v and 0xF, 16))
        }
        return sb.toString()
    }
}
