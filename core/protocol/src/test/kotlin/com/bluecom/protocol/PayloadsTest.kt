package com.bluecom.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PayloadsTest {

    @Test
    fun helloRoundTrip() {
        val hello = HelloPayload("Ayşe'nin telefonu 📱", capabilities = 0b101)
        assertEquals(hello, HelloPayload.decode(hello.encode()))
    }

    @Test
    fun helloTruncatesLongNamesOnCodePointBoundary() {
        val longName = "ğ".repeat(40) // 80 UTF-8 bytes
        val decoded = HelloPayload.decode(HelloPayload(longName).encode())!!
        assertTrue(decoded.displayName.toByteArray().size <= HelloPayload.MAX_NAME_BYTES)
        assertEquals("ğ".repeat(32), decoded.displayName)
    }

    @Test
    fun helloRejectsBadLength() {
        assertNull(HelloPayload.decode(byteArrayOf(0, 0, 0, 0, 5, 65)))
        assertNull(HelloPayload.decode(byteArrayOf(0, 0)))
    }

    @Test
    fun pongRoundTrip() {
        val pong = PongPayload(UInt.MAX_VALUE, 42u)
        assertEquals(pong, PongPayload.decode(pong.encode()))
        val withClock = PongPayload(1u, 2u, 3u)
        assertEquals(withClock, PongPayload.decode(withClock.encode()))
        assertNull(PongPayload.decode(ByteArray(7)))
        assertNull(PongPayload.decode(ByteArray(10)))
    }
}
