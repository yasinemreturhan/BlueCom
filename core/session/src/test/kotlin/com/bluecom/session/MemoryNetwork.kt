package com.bluecom.session

import com.bluecom.transport.PeerId
import com.bluecom.transport.Topology
import com.bluecom.transport.Transport
import com.bluecom.transport.TransportCapabilities
import com.bluecom.transport.TransportEvent
import com.bluecom.transport.TransportKind
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Test-only radio: an in-memory network following Nearby Connections semantics (both sides accept,
 * local disconnect is not reported locally, reliable in-order delivery). Used to exercise the
 * session protocol with several phones in one JVM. It is never part of the app.
 */
class MemoryNetwork {
    val nodes = linkedMapOf<String, MemoryTransport>()
    private val accepted = mutableSetOf<Pair<String, String>>()

    /** Pairs that cannot hear each other (simulates distance). */
    val outOfRange = mutableSetOf<Set<String>>()

    fun node(id: String) = MemoryTransport(id, this).also { nodes[id] = it }

    fun canHear(a: String, b: String) = setOf(a, b) !in outOfRange

    internal fun accept(from: String, to: String) {
        accepted += from to to
        if ((to to from) in accepted) {
            accepted -= from to to
            accepted -= to to from
            val a = nodes.getValue(from)
            val b = nodes.getValue(to)
            a.links += to
            b.links += from
            a.events.tryEmit(TransportEvent.Connected(PeerId(to)))
            b.events.tryEmit(TransportEvent.Connected(PeerId(from)))
        }
    }

    /** Breaks a link as if the radios lost each other: both sides see Disconnected. */
    fun drop(a: String, b: String) {
        val x = nodes.getValue(a)
        val y = nodes.getValue(b)
        if (x.links.remove(b)) x.events.tryEmit(TransportEvent.Disconnected(PeerId(b)))
        if (y.links.remove(a)) y.events.tryEmit(TransportEvent.Disconnected(PeerId(a)))
    }
}

class MemoryTransport(val id: String, private val net: MemoryNetwork) : Transport {
    override val kind = TransportKind.NEARBY_CONNECTIONS
    override val events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 100_000)

    var advertisedName: String? = null
        private set
    private var discovering = false
    val links = mutableSetOf<String>()
    var sentFrames = 0
        private set

    override fun capabilities() = TransportCapabilities(kind, true, null, 32_768, false, setOf(Topology.CLUSTER))

    override suspend fun startAdvertising(localName: String): Result<Unit> {
        advertisedName = localName
        net.nodes.values.filter { it !== this && it.discovering && net.canHear(id, it.id) }
            .forEach { it.events.tryEmit(TransportEvent.PeerFound(PeerId(id), localName)) }
        return Result.success(Unit)
    }

    override suspend fun stopAdvertising() {
        if (advertisedName == null) return
        advertisedName = null
        net.nodes.values.filter { it !== this && it.discovering }.forEach { it.events.tryEmit(TransportEvent.PeerLost(PeerId(id))) }
    }

    override suspend fun startDiscovery(): Result<Unit> {
        discovering = true
        net.nodes.values.forEach { other ->
            val name = other.advertisedName
            if (other !== this && name != null && net.canHear(id, other.id)) events.tryEmit(TransportEvent.PeerFound(PeerId(other.id), name))
        }
        return Result.success(Unit)
    }

    override suspend fun stopDiscovery() {
        discovering = false
    }

    override suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit> {
        val other = net.nodes[peer.value] ?: return Result.failure(IllegalStateException("unknown"))
        val otherName = other.advertisedName ?: return Result.failure(IllegalStateException("not advertising"))
        if (!net.canHear(id, other.id)) return Result.failure(IllegalStateException("out of range"))
        events.tryEmit(TransportEvent.ConnectionInitiated(peer, otherName, "0000", incoming = false))
        other.events.tryEmit(TransportEvent.ConnectionInitiated(PeerId(id), localName, "0000", incoming = true))
        return Result.success(Unit)
    }

    override suspend fun acceptConnection(peer: PeerId): Result<Unit> {
        net.accept(id, peer.value)
        return Result.success(Unit)
    }

    override suspend fun rejectConnection(peer: PeerId): Result<Unit> {
        events.tryEmit(TransportEvent.ConnectionFailed(peer, "rejected"))
        net.nodes[peer.value]?.events?.tryEmit(TransportEvent.ConnectionFailed(PeerId(id), "rejected"))
        return Result.success(Unit)
    }

    override suspend fun disconnect(peer: PeerId) {
        links.remove(peer.value)
        val other = net.nodes[peer.value] ?: return
        if (other.links.remove(id)) other.events.tryEmit(TransportEvent.Disconnected(PeerId(id)))
    }

    override suspend fun send(peer: PeerId, bytes: ByteArray): Result<Unit> {
        if (peer.value !in links) return Result.failure(IllegalStateException("not connected"))
        sentFrames++
        net.nodes.getValue(peer.value).events.tryEmit(TransportEvent.PayloadReceived(PeerId(id), bytes))
        return Result.success(Unit)
    }

    override suspend fun stopAll() {
        stopAdvertising()
        stopDiscovery()
        links.toList().forEach { disconnect(PeerId(it)) }
    }
}
