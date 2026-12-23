package com.bluecom.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class StreamLinksTest {

    private class Side(name: String) {
        val events = LinkedBlockingQueue<TransportEvent>()
        val links = StreamLinks { events.put(it) }
        fun next(): TransportEvent = events.poll(5, TimeUnit.SECONDS) ?: error("timeout waiting for event")
        inline fun <reified T : TransportEvent> expect(): T {
            val e = next()
            assertTrue("expected ${T::class.simpleName} but got $e", e is T)
            return e as T
        }
    }

    private fun pipePair(): Pair<Side, Side> {
        val a = Side("a")
        val b = Side("b")
        val aToB = PipedOutputStream()
        val bIn = PipedInputStream(aToB, 1 shl 16)
        val bToA = PipedOutputStream()
        val aIn = PipedInputStream(bToA, 1 shl 16)
        a.links.attach(PeerId("b"), aIn, aToB, Closeable { aToB.close(); aIn.close() }, incoming = false, localName = "Alice")
        b.links.attach(PeerId("a"), bIn, bToA, Closeable { bToA.close(); bIn.close() }, incoming = true, localName = "Bob")
        return a to b
    }

    @Test
    fun handshakeShowsMatchingCodesAndConnectsAfterBothAccept() {
        val (a, b) = pipePair()
        val ia = a.expect<TransportEvent.ConnectionInitiated>()
        val ib = b.expect<TransportEvent.ConnectionInitiated>()
        assertEquals("Bob", ia.name)
        assertEquals("Alice", ib.name)
        assertEquals(ia.authDigits, ib.authDigits)
        assertEquals(4, ia.authDigits.length)
        assertTrue(ib.incoming)

        a.links.accept(PeerId("b"))
        b.links.accept(PeerId("a"))
        a.expect<TransportEvent.Connected>()
        b.expect<TransportEvent.Connected>()

        a.links.send(PeerId("b"), byteArrayOf(1, 2, 3)).getOrThrow()
        assertArrayEquals(byteArrayOf(1, 2, 3), b.expect<TransportEvent.PayloadReceived>().bytes)

        a.links.disconnect(PeerId("b"))
        b.expect<TransportEvent.Disconnected>()
    }

    @Test
    fun rejectionFailsBothSides() {
        val (a, b) = pipePair()
        a.expect<TransportEvent.ConnectionInitiated>()
        b.expect<TransportEvent.ConnectionInitiated>()
        b.links.reject(PeerId("a"))
        b.expect<TransportEvent.ConnectionFailed>()
        a.expect<TransportEvent.ConnectionFailed>()
    }

    @Test
    fun sendBeforeConnectedFails() {
        val (a, _) = pipePair()
        assertTrue(a.links.send(PeerId("b"), byteArrayOf(1)).isFailure)
    }
}
