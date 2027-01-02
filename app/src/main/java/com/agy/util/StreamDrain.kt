package com.agy.util

import java.io.IOException
import java.io.InputStream

/** Discards a process stream so the child never blocks on a full pipe. */
object StreamDrain {
    @JvmStatic
    @Throws(IOException::class)
    fun drain(input: InputStream) {
        val buffer = ByteArray(8192)
        while (input.read(buffer) > 0) {
            // discard process output
        }
    }
}
