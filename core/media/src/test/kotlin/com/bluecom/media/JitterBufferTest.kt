package com.bluecom.media

import com.bluecom.media.JitterBuffer.Output
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JitterBufferTest {

    private fun frame(i: Int) = byteArrayOf(i.toByte())
    private fun JitterBuffer.pushAt(index: Int, arrival: Long) = push(index.toUInt(), frame(index), arrival)
    private fun Output.played(): Int = (this as Output.Play).opus[0].toInt()

    @Test
    fun waitsForTargetDelayThenPlaysInOrder() {
        val jb = JitterBuffer(minDelayMs = 40)
        jb.pushAt(0, 0)
        assertEquals(Output.Idle, jb.pop(0))
        jb.pushAt(1, 20)
        assertEquals(0, jb.pop(20).played())
        assertEquals(1, jb.pop(40).played())
    }

    @Test
    fun reordersFramesWithinTheBuffer() {
        val jb = JitterBuffer(minDelayMs = 60)
        jb.pushAt(0, 0)
        jb.pushAt(2, 20)
        jb.pushAt(1, 30)
        assertEquals(listOf(0, 1, 2), (0..2).map { jb.pop(60L + it * 20).played() })
    }

    @Test
    fun missingFrameIsConcealedWithFecFromNextFrame() {
        val jb = JitterBuffer(minDelayMs = 40)
        jb.pushAt(0, 0)
        jb.pushAt(2, 40)
        jb.pushAt(3, 60)
        assertEquals(0, jb.pop(60).played())
        val conceal = jb.pop(80) as Output.Conceal
        assertArrayEquals(frame(2), conceal.fecSource)
        assertEquals(2, jb.pop(100).played())
        assertEquals(1L, jb.stats.concealed)
    }

    @Test
    fun lateFramesAreDropped() {
        val jb = JitterBuffer(minDelayMs = 40)
        jb.pushAt(0, 0)
        jb.pushAt(2, 40)
        jb.pop(40)
        jb.pop(60) // slot 1 concealed
        jb.pushAt(1, 70)
        assertEquals(1L, jb.stats.late)
        assertEquals(2, jb.pop(80).played())
    }

    @Test
    fun duplicatesAreIgnored() {
        val jb = JitterBuffer()
        jb.pushAt(5, 0)
        jb.pushAt(5, 1)
        assertEquals(1L, jb.stats.duplicates)
    }

    @Test
    fun underrunConcealsBrieflyThenGoesIdle() {
        val jb = JitterBuffer(minDelayMs = 40, concealFrames = 2)
        jb.pushAt(0, 0)
        jb.pushAt(1, 20)
        jb.pop(40)
        jb.pop(60)
        assertNull((jb.pop(80) as Output.Conceal).fecSource)
        assertTrue(jb.pop(100) is Output.Conceal)
        assertEquals(Output.Idle, jb.pop(120))
        assertTrue(!jb.isPlaying)

        // A new talk spurt buffers again before playing.
        jb.pushAt(50, 1000)
        assertEquals(Output.Idle, jb.pop(1000))
        jb.pushAt(51, 1020)
        assertEquals(50, jb.pop(1020).played())
    }

    @Test
    fun burstAfterStallIsTrimmedBackToTargetDelay() {
        val jb = JitterBuffer(minDelayMs = 40, maxDelayMs = 40)
        jb.pushAt(0, 0)
        jb.pushAt(1, 20)
        assertEquals(0, jb.pop(20).played())
        // Reliable transport stalls 400 ms, then delivers 20 frames at once.
        for (i in 2..21) jb.pushAt(i, 420)
        val next = jb.pop(440).played()
        assertTrue("expected to skip stale audio, played $next", next > 10)
        assertTrue(jb.stats.discarded > 0)
        assertTrue(jb.stats.bufferedMs <= 40 + 80)
    }

    @Test
    fun handlesFrameIndexWrapAround() {
        val jb = JitterBuffer(minDelayMs = 40)
        val start = UInt.MAX_VALUE - 1u
        jb.push(start, byteArrayOf(1), 0)
        jb.push(start + 1u, byteArrayOf(2), 20)
        jb.push(start + 2u, byteArrayOf(3), 40) // wraps to 0
        assertEquals(listOf(1, 2, 3), (0..2).map { jb.pop(40L + it * 20).played() })
    }

    @Test
    fun capacityLimitDropsOldest() {
        val jb = JitterBuffer(maxFrames = 5)
        for (i in 0 until 8) jb.pushAt(i, 0)
        assertEquals(3L, jb.stats.discarded)
    }
}
