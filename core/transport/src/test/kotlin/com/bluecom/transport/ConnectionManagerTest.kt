package com.bluecom.transport

import com.bluecom.protocol.DecodeResult
import com.bluecom.protocol.Frame
import com.bluecom.protocol.FrameCodec
import com.bluecom.protocol.FrameType
import com.bluecom.protocol.HelloPayload
import com.bluecom.protocol.PongPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test double that records outgoing traffic; it never pretends to be a real link. */
private class RecordingTransport : Transport {
    override val kind = TransportKind.NEARBY_CONNECTIONS
    override val events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    val sent = mutableListOf<Pair<PeerId, ByteArray>>()
    var discoveryResult: Result<Unit> = Result.success(Unit)

    override fun capabilities() = TransportCapabilities(
        kind = kind,
        available = true,
        maxPayloadBytes = 32_768,
        supportsUnreliableDelivery = false,
        topologies = setOf(Topology.CLUSTER),
    )

    override suspend fun startAdvertising(localName: String) = Result.success(Unit)
    override suspend fun stopAdvertising() = Unit
    override suspend fun startDiscovery() = discoveryResult
    override suspend fun stopDiscovery() = Unit
    override suspend fun requestConnection(peer: PeerId, localName: String) = Result.success(Unit)
    val accepted = mutableListOf<PeerId>()
    override suspend fun acceptConnection(peer: PeerId): Result<Unit> {
        accepted += peer
        return Result.success(Unit)
    }
    override suspend fun rejectConnection(peer: PeerId) = Result.success(Unit)
    override suspend fun disconnect(peer: PeerId) = Unit
    override suspend fun send(peer: PeerId, bytes: ByteArray): Result<Unit> {
        sent += peer to bytes
        return Result.success(Unit)
    }

    override suspend fun stopAll() = Unit

    fun sentFrames(): List<Frame> = sent.map { (FrameCodec.decode(it.second) as DecodeResult.Ok).frame }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionManagerTest {

    private val transport = RecordingTransport()
    private var now = 1_000L
    private val peer = PeerId("ep-1")
    private val me = LocalIdentity(nodeId = 0x1234L, displayName = "Guide")

    private fun TestScope.manager() = ConnectionManager(transport, { me }, { now }, backgroundScope, keepAliveMs = 0, initialSequence = 0)

    private suspend fun connect(manager: ConnectionManager) {
        transport.events.emit(TransportEvent.PeerFound(peer, "Remote"))
        manager.connect(peer)
        transport.events.emit(TransportEvent.ConnectionInitiated(peer, "Remote", "1234", incoming = false))
        manager.accept(peer)
        transport.events.emit(TransportEvent.Connected(peer))
    }

    private fun incoming(type: FrameType, payload: ByteArray = Frame.EMPTY, sequence: UInt = 1u, timestamp: UInt = 0u) =
        TransportEvent.PayloadReceived(
            peer,
            FrameCodec.encode(Frame(type = type, sessionId = 0, sourceId = 0x99L, sequence = sequence, timestampMs = timestamp, payload = payload)),
        )

    @Test
    fun discoveryTracksFoundAndLostPeers() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        manager.startDiscovery()
        transport.events.emit(TransportEvent.PeerFound(peer, "Remote"))
        transport.events.emit(TransportEvent.PeerFound(PeerId("ep-2"), "Other"))
        assertEquals(2, manager.state.value.discovered.size)
        transport.events.emit(TransportEvent.PeerLost(peer))
        assertEquals(listOf(DiscoveredPeer(PeerId("ep-2"), "Other")), manager.state.value.discovered)
        assertTrue(manager.state.value.discovering)
    }

    @Test
    fun failedDiscoveryDoesNotReportDiscovering() = runTest(UnconfinedTestDispatcher()) {
        transport.discoveryResult = Result.failure(IllegalStateException("missing permission"))
        val manager = manager()
        assertTrue(manager.startDiscovery().isFailure)
        assertEquals(false, manager.state.value.discovering)
    }

    @Test
    fun connectionLifecycleMovesFromRequestingToConnectedAndSendsHello() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        transport.events.emit(TransportEvent.PeerFound(peer, "Remote"))
        manager.connect(peer)
        assertEquals(setOf(peer), manager.state.value.requesting)

        transport.events.emit(TransportEvent.ConnectionInitiated(peer, "Remote", "4821", incoming = false))
        assertEquals(emptySet<PeerId>(), manager.state.value.requesting)
        assertEquals("4821", manager.state.value.pending.single().authDigits)

        transport.events.emit(TransportEvent.Connected(peer))
        val state = manager.state.value
        assertTrue(state.pending.isEmpty())
        assertEquals("Remote", state.connected.single().endpointName)

        val (hello, autoPing) = transport.sentFrames()
        assertEquals(FrameType.PING, autoPing.type)
        assertEquals(FrameType.HELLO, hello.type)
        assertEquals(me.nodeId, hello.sourceId)
        assertEquals("Guide", HelloPayload.decode(hello.payload)?.displayName)
    }

    @Test
    fun remoteHelloIdentifiesPeer() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.events.emit(incoming(FrameType.HELLO, HelloPayload("Listener 7").encode()))
        val connected = manager.state.value.connected.single()
        assertEquals(0x99L, connected.nodeId)
        assertEquals("Listener 7", connected.displayName)
    }

    @Test
    fun answersPingWithPongEchoingSequenceAndTimestamp() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.sent.clear()
        transport.events.emit(incoming(FrameType.PING, sequence = 77u, timestamp = 5555u))
        val pong = transport.sentFrames().single()
        assertEquals(FrameType.PONG, pong.type)
        assertEquals(PongPayload(77u, 5555u, now.toUInt()), PongPayload.decode(pong.payload))
    }

    @Test
    fun measuresRoundTripTimeFromPong() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.sent.clear()
        manager.ping(peer)
        val ping = transport.sentFrames().single()
        assertEquals(FrameType.PING, ping.type)

        now += 42
        transport.events.emit(incoming(FrameType.PONG, PongPayload(ping.sequence, ping.timestampMs).encode()))
        val connected = manager.state.value.connected.single()
        assertEquals(42L, connected.lastRttMs)
        assertEquals(2, connected.pingsSent) // one automatic ping on connect
        assertEquals(1, connected.pongsReceived)
    }

    @Test
    fun estimatesClockOffsetFromPong() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.sent.clear()
        manager.ping(peer)
        val ping = transport.sentFrames().single()
        now += 40
        // Remote clock is 10_000 ms ahead; it answered half way through the round trip.
        val remoteAtReply = (ping.timestampMs.toLong() + 20 + 10_000).toUInt()
        transport.events.emit(incoming(FrameType.PONG, PongPayload(ping.sequence, ping.timestampMs, remoteAtReply).encode()))
        assertEquals(10_000L, manager.state.value.connected.single().clockOffsetMs)
    }

    @Test
    fun sessionFramesArePublishedAndAutoAcceptPolicyIsApplied() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        val received = mutableListOf<ReceivedFrame>()
        backgroundScope.launch { manager.frames.collect { received += it } }
        manager.autoAcceptPolicy = { it.incoming }
        transport.events.emit(TransportEvent.ConnectionInitiated(peer, "Joiner", "1111", incoming = true))
        assertEquals(listOf(peer), transport.accepted)

        transport.events.emit(incoming(FrameType.AUDIO, byteArrayOf(9)))
        assertEquals(FrameType.AUDIO, received.single().frame.type)
    }

    @Test
    fun sequenceBumpOnlyMovesForward() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        manager.bumpSequence(1000u)
        assertEquals(1001u, manager.newFrame(FrameType.AUDIO, 1L).sequence)
        manager.bumpSequence(5u)
        assertEquals(1002u, manager.newFrame(FrameType.AUDIO, 1L).sequence)
    }

    @Test
    fun roundTripSurvivesClockWrapAt32Bits() = runTest(UnconfinedTestDispatcher()) {
        now = 0xFFFF_FFF0L
        val manager = manager()
        connect(manager)
        transport.sent.clear()
        manager.ping(peer)
        val ping = transport.sentFrames().single()
        now += 0x20
        transport.events.emit(incoming(FrameType.PONG, PongPayload(ping.sequence, ping.timestampMs).encode()))
        assertEquals(0x20L, manager.state.value.connected.single().lastRttMs)
    }

    @Test
    fun malformedPayloadIsDroppedAndLogged() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.events.emit(TransportEvent.PayloadReceived(peer, byteArrayOf(1, 2, 3)))
        assertTrue(manager.state.value.log.last().message.startsWith("Dropped frame"))
        assertEquals(1, manager.state.value.connected.size)
    }

    @Test
    fun failureAndDisconnectClearState() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        manager.connect(peer)
        transport.events.emit(TransportEvent.ConnectionFailed(peer, "rejected"))
        assertTrue(manager.state.value.requesting.isEmpty())

        connect(manager)
        assertEquals(null, manager.state.value.linkLostAtMs)
        now = 5_000L
        transport.events.emit(TransportEvent.Disconnected(peer))
        assertTrue(manager.state.value.connected.isEmpty())
        assertEquals(5_000L, manager.state.value.linkLostAtMs)

        connect(manager)
        assertEquals(null, manager.state.value.linkLostAtMs)
    }

    @Test
    fun localDisconnectSendsByeAndRemovesPeer() = runTest(UnconfinedTestDispatcher()) {
        val manager = manager()
        connect(manager)
        transport.sent.clear()
        manager.disconnect(peer)
        assertEquals(FrameType.BYE, transport.sentFrames().single().type)
        assertTrue(manager.state.value.connected.isEmpty())
    }
}
