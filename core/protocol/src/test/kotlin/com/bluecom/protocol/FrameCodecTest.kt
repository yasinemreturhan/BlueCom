package com.bluecom.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCodecTest {

    private fun sample(payload: ByteArray = byteArrayOf(1, 2, 3)) = Frame(
        type = FrameType.AUDIO,
        flags = Frame.FLAG_ENCRYPTED,
        hopLimit = 3,
        hopCount = 1,
        sessionId = 0x0102030405060708L,
        sourceId = -1L,
        sequence = UInt.MAX_VALUE,
        timestampMs = 123_456u,
        payload = payload,
    )

    @Test
    fun roundTrip() {
        val frame = sample()
        val encoded = FrameCodec.encode(frame)
        assertEquals(FrameCodec.HEADER_SIZE + 3, encoded.size)
        assertEquals(DecodeResult.Ok(frame), FrameCodec.decode(encoded))
    }

    @Test
    fun roundTripEmptyAndMaxPayload() {
        listOf(ByteArray(0), ByteArray(Frame.MAX_PAYLOAD_BYTES) { it.toByte() }).forEach { payload ->
            val frame = sample(payload)
            assertEquals(DecodeResult.Ok(frame), FrameCodec.decode(FrameCodec.encode(frame)))
        }
    }

    @Test
    fun headerLayoutIsBigEndian() {
        val encoded = FrameCodec.encode(sample())
        assertEquals(0xBC, encoded[0].toInt() and 0xFF)
        assertEquals(FrameCodec.VERSION, encoded[1].toInt())
        assertEquals(FrameType.AUDIO.wire, encoded[2].toInt())
        assertEquals(3, encoded[7].toInt())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), encoded.copyOfRange(8, 16))
    }

    @Test
    fun rejectsMalformedInput() {
        val good = FrameCodec.encode(sample())
        assertError(FrameCodec.decode(good.copyOf(10)))
        assertError(FrameCodec.decode(good.copyOf().also { it[0] = 0 }))
        assertError(FrameCodec.decode(good.copyOf().also { it[1] = 9 }))
        assertError(FrameCodec.decode(good.copyOf().also { it[2] = 0x7F }))
        assertError(FrameCodec.decode(good.copyOf(good.size - 1)))
        assertError(FrameCodec.decode(good + 0))
        assertError(FrameCodec.decode(good.copyOf().also { it[6] = 0x7F; it[7] = 0x7F }))
    }

    @Test
    fun associatedDataIgnoresRelayMutableFields() {
        val original = FrameCodec.encode(sample())
        val relayed = FrameCodec.encode(sample().copy(hopLimit = 2, hopCount = 2))
        assertArrayEquals(FrameCodec.associatedData(original), FrameCodec.associatedData(relayed))

        val otherSequence = FrameCodec.encode(sample().copy(sequence = 1u))
        assertFalse(FrameCodec.associatedData(original).contentEquals(FrameCodec.associatedData(otherSequence)))
    }

    private fun assertError(result: DecodeResult) {
        assertTrue("expected error but got $result", result is DecodeResult.Error)
    }
}
