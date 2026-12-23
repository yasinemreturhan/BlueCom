package com.bluecom.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPacketTest {

    @Test
    fun roundTripMultiFrame() {
        val packet = AudioPacket(AudioProfile.LOW_BANDWIDTH, 4_000_000_000u, listOf(byteArrayOf(1, 2), byteArrayOf(3)), startOfSpurt = true)
        val decoded = AudioPacket.decode(packet.encode())!!
        assertEquals(AudioProfile.LOW_BANDWIDTH, decoded.profile)
        assertEquals(4_000_000_000u, decoded.firstFrameIndex)
        assertTrue(decoded.startOfSpurt)
        assertArrayEquals(byteArrayOf(1, 2), decoded.frames[0])
        assertArrayEquals(byteArrayOf(3), decoded.frames[1])
    }

    @Test
    fun rejectsTruncatedOrPaddedInput() {
        val bytes = AudioPacket(AudioProfile.BALANCED, 1u, listOf(ByteArray(10))).encode()
        assertNull(AudioPacket.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(AudioPacket.decode(bytes + 0))
        assertNull(AudioPacket.decode(bytes.copyOf().also { it[1] = 99 }))
        assertNull(AudioPacket.decode(bytes.copyOf().also { it[3] = 0 }))
    }

    @Test
    fun profileFrameSizes() {
        assertEquals(320, AudioProfile.BALANCED.samplesPerFrame)
        assertEquals(960, AudioProfile.HIGH_QUALITY.samplesPerFrame)
        assertEquals(AudioProfile.LOW_BANDWIDTH, AudioProfile.BALANCED.lower())
        assertEquals(AudioProfile.HIGH_QUALITY, AudioProfile.HIGH_QUALITY.higher())
    }

    @Test
    fun mixerSumsAndClips() {
        val mixer = PcmMixer(3)
        mixer.add(shortArrayOf(100, 30_000, -30_000))
        mixer.add(shortArrayOf(50, 10_000, -10_000))
        val out = ShortArray(3)
        mixer.mixTo(out)
        assertArrayEquals(shortArrayOf(150, Short.MAX_VALUE, Short.MIN_VALUE), out)
    }
}
