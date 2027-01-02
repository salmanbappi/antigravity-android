package com.agy.install

import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** Low-level ustar header field parsing. */
object TarHeader {
    @JvmStatic
    @Throws(IOException::class)
    fun readBlock(input: InputStream, block: ByteArray): Boolean {
        var off = 0
        while (off < block.size) {
            val read = input.read(block, off, block.size - off)
            if (read < 0) {
                if (off == 0) return false
                throw IOException("truncated tar header")
            }
            off += read
        }
        return true
    }

    @JvmStatic
    fun isZeroBlock(block: ByteArray): Boolean = block.all { it == 0.toByte() }

    @JvmStatic
    fun readField(block: ByteArray, off: Int, len: Int): String {
        val end = off + len
        var i = off
        while (i < end && block[i] != 0.toByte()) i++
        return String(block, off, i - off, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun readOctal(block: ByteArray, off: Int, len: Int): Long {
        val end = off + len
        var i = off
        while (i < end && (block[i] == ' '.code.toByte() || block[i] == 0.toByte())) i++
        val start = i
        while (i < end && block[i] >= '0'.code.toByte() && block[i] <= '7'.code.toByte()) i++
        if (i == start) return 0L
        return String(block, start, i - start, StandardCharsets.US_ASCII).toLong(8)
    }
}
