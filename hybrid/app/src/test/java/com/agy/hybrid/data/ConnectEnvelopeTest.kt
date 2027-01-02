package com.agy.hybrid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

class ConnectEnvelopeTest {
    @Test
    fun roundTripsDataAndEndStreamFrames() {
        val out = ByteArrayOutputStream()
        out.write(ConnectEnvelope.encode("""{"hello":"world"}"""))
        out.write(ConnectEnvelope.encode("{}", flags = ConnectEnvelope.FLAG_END_STREAM))

        val input = ByteArrayInputStream(out.toByteArray())
        val first = ConnectEnvelope.readFrame(input)
        assertNotNull(first)
        assertFalse(first!!.isEndStream)
        assertFalse(first.isCompressed)
        assertEquals("""{"hello":"world"}""", first.payloadUtf8())

        val second = ConnectEnvelope.readFrame(input)
        assertNotNull(second)
        assertTrue(second!!.isEndStream)
        assertEquals("{}", second.payloadUtf8())

        assertNull(ConnectEnvelope.readFrame(input))
    }

    @Test(expected = EOFException::class)
    fun throwsOnTruncatedFramePayload() {
        val broken = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x0A, 'a'.code.toByte())
        ConnectEnvelope.readFrame(ByteArrayInputStream(broken))
    }
}
