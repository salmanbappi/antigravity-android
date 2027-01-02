package com.agy.hybrid.data

import java.io.EOFException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Pure ConnectRPC streaming envelope codec (`application/connect+json`).
 *
 * Each frame is:
 *   [1 byte flags] [4 bytes big-endian unsigned length] [payload bytes]
 *
 * Flags:
 *   0x01 = compressed (not requested by this client)
 *   0x02 = end-of-stream response frame (JSON trailer / optional error)
 */
object ConnectEnvelope {
    const val FLAG_COMPRESSED: Int = 0x01
    const val FLAG_END_STREAM: Int = 0x02
    const val HEADER_SIZE: Int = 5

    data class Frame(
        val flags: Int,
        val payload: ByteArray,
    ) {
        val isCompressed: Boolean get() = (flags and FLAG_COMPRESSED) != 0
        val isEndStream: Boolean get() = (flags and FLAG_END_STREAM) != 0

        fun payloadUtf8(): String = String(payload, StandardCharsets.UTF_8)
    }

    fun encode(jsonPayload: String, flags: Int = 0): ByteArray {
        val body = jsonPayload.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(HEADER_SIZE + body.size)
        out[0] = (flags and 0xFF).toByte()
        out[1] = ((body.size ushr 24) and 0xFF).toByte()
        out[2] = ((body.size ushr 16) and 0xFF).toByte()
        out[3] = ((body.size ushr 8) and 0xFF).toByte()
        out[4] = (body.size and 0xFF).toByte()
        System.arraycopy(body, 0, out, HEADER_SIZE, body.size)
        return out
    }

    fun readFrame(input: InputStream, maxPayloadBytes: Int = 16 * 1024 * 1024): Frame? {
        val header = ByteArray(HEADER_SIZE)
        val firstRead = input.read(header, 0, 1)
        if (firstRead == -1) return null
        readFully(input, header, 1, HEADER_SIZE - 1)

        val flags = header[0].toInt() and 0xFF
        val length =
            ((header[1].toInt() and 0xFF) shl 24) or
                ((header[2].toInt() and 0xFF) shl 16) or
                ((header[3].toInt() and 0xFF) shl 8) or
                (header[4].toInt() and 0xFF)

        require(length >= 0 && length <= maxPayloadBytes) {
            "Connect frame length out of bounds: $length"
        }

        val payload = ByteArray(length)
        if (length > 0) {
            readFully(input, payload, 0, length)
        }
        return Frame(flags = flags, payload = payload)
    }

    private fun readFully(input: InputStream, target: ByteArray, offset: Int, length: Int) {
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val n = input.read(target, pos, end - pos)
            if (n == -1) throw EOFException("Unexpected EOF inside ConnectRPC frame")
            pos += n
        }
    }
}
