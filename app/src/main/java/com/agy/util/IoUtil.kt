package com.agy.util

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset

/** Generic stream/file plumbing shared across installers and runtime code. */
object IoUtil {
    @JvmStatic
    @Throws(IOException::class)
    fun pipe(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var read: Int
        while (input.read(buffer).also { read = it } > 0) {
            output.write(buffer, 0, read)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readAllBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var read: Int
        while (input.read(buffer).also { read = it } > 0) {
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readAll(input: InputStream, charset: String): String =
        String(readAllBytes(input), Charset.forName(charset))

    @JvmStatic
    @Throws(IOException::class)
    fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val read = input.read(buf, off, buf.size - off)
            if (read < 0) break
            off += read
        }
        return off
    }

    @JvmStatic
    fun closeQuietly(closeable: Closeable?) {
        if (closeable != null) {
            try {
                closeable.close()
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    fun deleteQuietly(file: File?) {
        if (file != null && file.exists()) {
            file.delete()
        }
    }
}
