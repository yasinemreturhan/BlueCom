package com.bluecom.transport

import com.bluecom.protocol.DecodeResult
import com.bluecom.protocol.Frame
import com.bluecom.protocol.FrameCodec
import com.bluecom.protocol.FrameType
import com.bluecom.protocol.HelloPayload
import com.bluecom.protocol.PongPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

/** A frame that is not link control, handed to the session layer together with its raw bytes for forwarding. */
class ReceivedFrame(val peer: PeerId, val frame: Frame, val raw: ByteArray, val arrivalMs: Long)

/**
 * Owns link state for one [Transport]: discovery results, pending and established connections,
 * the HELLO handshake, keep-alive PING/PONG with RTT and clock-offset estimation. Everything that
 * is not link control is published on [frames] for the session layer.
 *
 * @param clockMs monotonic millisecond clock (SystemClock.elapsedRealtime on Android).
 */
class ConnectionManager(
    private val transport: Transport,
    private val identity: suspend () -> LocalIdentity,
    private val clockMs: () -> Long,
    private val scope: CoroutineScope,
    private val keepAliveMs: Long = 5_000,
    /**
     * Starting point for sequence numbers. Random per process so a restarted app does not reuse
     * (node, sequence) pairs that neighbours still remember as duplicates.
     */
    initialSequence: Long = SecureRandom().nextInt(Int.MAX_VALUE).toLong(),
) {
    private val _state = MutableStateFlow(ConnectionState(transport = transport.capabilities()))
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _frames = MutableSharedFlow<ReceivedFrame>(extraBufferCapacity = 512)
    val frames: SharedFlow<ReceivedFrame> = _frames.asSharedFlow()

    /** Last sequence number used. Only ever moves forward. */
    private val sequence = AtomicLong(initialSequence)

    /**
     * Decides whether a pending connection is accepted without asking the user. Set by the session
     * layer while hosting, relaying or joining; null means every connection needs manual approval.
     */
    @Volatile
    var autoAcceptPolicy: ((PendingConnection) -> Boolean)? = null

    private var keepAliveJob: Job? = null

    init {
        scope.launch { transport.events.collect(::onEvent) }
    }

    val transportKind: TransportKind get() = transport.kind

    fun refreshCapabilities() {
        _state.update { it.copy(transport = transport.capabilities()) }
    }

    /** Advertises [name], or the display name when null. */
    suspend fun startAdvertising(name: String? = null): Result<Unit> {
        if (_state.value.advertising) transport.stopAdvertising()
        val advertised = name ?: identity().displayName
        return transport.startAdvertising(advertised)
            .onSuccess {
                _state.update { it.copy(advertising = true, advertisedName = advertised) }
                log("Advertising started")
            }
            .onFailure {
                _state.update { it.copy(advertising = false, advertisedName = null) }
                log("Advertising failed: ${it.message}")
            }
    }

    suspend fun stopAdvertising() {
        transport.stopAdvertising()
        _state.update { it.copy(advertising = false, advertisedName = null) }
        log("Advertising stopped")
    }

    suspend fun startDiscovery(): Result<Unit> {
        if (_state.value.discovering) return Result.success(Unit)
        return transport.startDiscovery()
            .onSuccess {
                _state.update { it.copy(discovering = true, discovered = emptyList()) }
                log("Discovery started")
            }
            .onFailure { log("Discovery failed: ${it.message}") }
    }

    suspend fun stopDiscovery() {
        transport.stopDiscovery()
        _state.update { it.copy(discovering = false) }
        log("Discovery stopped")
    }

    suspend fun connect(peer: PeerId): Result<Unit> {
        _state.update { it.copy(requesting = it.requesting + peer) }
        return transport.requestConnection(peer, _state.value.advertisedName ?: identity().displayName)
            .onSuccess { log("Connection requested: ${nameOf(peer)}") }
            .onFailure { error ->
                _state.update { it.copy(requesting = it.requesting - peer) }
                log("Connection request to ${nameOf(peer)} failed: ${error.message}")
            }
    }

    suspend fun accept(peer: PeerId): Result<Unit> =
        transport.acceptConnection(peer)
            .onSuccess { log("Accepted ${nameOf(peer)}, waiting for the other side") }
            .onFailure { log("Accept failed: ${it.message}") }

    suspend fun reject(peer: PeerId): Result<Unit> {
        _state.update { s -> s.copy(pending = s.pending.filterNot { it.peer == peer }) }
        return transport.rejectConnection(peer)
            .onSuccess { log("Rejected ${nameOf(peer)}") }
            .onFailure { log("Reject failed: ${it.message}") }
    }

    suspend fun disconnect(peer: PeerId) {
        val name = nameOf(peer)
        send(peer, linkFrame(FrameType.BYE))
        transport.disconnect(peer)
        _state.update { s -> s.copy(connected = s.connected.filterNot { it.peer == peer }) }
        log("Disconnected from $name")
    }

    suspend fun ping(peer: PeerId): Result<Unit> {
        val result = send(peer, linkFrame(FrameType.PING))
        if (result.isSuccess) updatePeer(peer) { it.copy(pingsSent = it.pingsSent + 1) }
        return result
    }

    suspend fun stopAll() {
        _state.value.connected.forEach { send(it.peer, linkFrame(FrameType.BYE)) }
        transport.stopAll()
        keepAliveJob?.cancel()
        keepAliveJob = null
        _state.update {
            it.copy(
                advertising = false,
                advertisedName = null,
                discovering = false,
                discovered = emptyList(),
                requesting = emptySet(),
                pending = emptyList(),
                connected = emptyList(),
                linkLostAtMs = null,
            )
        }
        log("Stopped all")
    }

    /** Builds a frame originating from this node with the next sequence number. */
    suspend fun newFrame(
        type: FrameType,
        sessionId: Long,
        payload: ByteArray = Frame.EMPTY,
        flags: Int = 0,
        hopLimit: Int = Frame.DEFAULT_HOP_LIMIT,
        timestampMs: Long = clockMs(),
    ): Frame = Frame(
        type = type,
        flags = flags,
        hopLimit = hopLimit,
        sessionId = sessionId,
        sourceId = identity().nodeId,
        sequence = sequence.incrementAndGet().toUInt(),
        timestampMs = timestampMs.toUInt(),
        payload = payload,
    )

    /** Reserves the next sequence number without building a frame (for frames whose payload depends on it). */
    fun nextSequence(): UInt = sequence.incrementAndGet().toUInt()

    /** Ensures future sequence numbers are greater than [floor] (after rejoining a session). */
    fun bumpSequence(floor: UInt) {
        sequence.updateAndGet { maxOf(it, floor.toLong()) }
    }

    suspend fun send(peer: PeerId, frame: Frame): Result<Unit> = sendEncoded(peer, FrameCodec.encode(frame), frame.type)

    suspend fun sendEncoded(peer: PeerId, bytes: ByteArray, type: FrameType? = null): Result<Unit> =
        transport.send(peer, bytes).onFailure { log("Send ${type ?: "frame"} to ${nameOf(peer)} failed: ${it.message}") }

    /** Sends [bytes] on every established link except [except]. */
    suspend fun broadcastEncoded(bytes: ByteArray, except: PeerId? = null) {
        _state.value.connected.forEach { if (it.peer != except) transport.send(it.peer, bytes) }
    }

    fun peerForNode(nodeId: Long): ConnectedPeer? = _state.value.connected.firstOrNull { it.nodeId == nodeId }

    private suspend fun onEvent(event: TransportEvent) {
        when (event) {
            is TransportEvent.PeerFound -> _state.update { s ->
                s.copy(discovered = s.discovered.filterNot { it.peer == event.peer } + DiscoveredPeer(event.peer, event.name))
            }.also { log("Found ${event.name}") }

            is TransportEvent.PeerLost -> {
                log("Lost ${nameOf(event.peer)}")
                _state.update { s -> s.copy(discovered = s.discovered.filterNot { it.peer == event.peer }) }
            }

            is TransportEvent.ConnectionInitiated -> {
                val pending = PendingConnection(event.peer, event.name, event.authDigits, event.incoming)
                _state.update { s ->
                    s.copy(
                        requesting = s.requesting - event.peer,
                        pending = s.pending.filterNot { it.peer == event.peer } + pending,
                    )
                }
                log("${if (event.incoming) "Incoming" else "Outgoing"} connection with ${event.name}, code ${event.authDigits}")
                if (autoAcceptPolicy?.invoke(pending) == true) accept(event.peer)
            }

            is TransportEvent.Connected -> {
                val name = nameOf(event.peer)
                _state.update { s ->
                    s.copy(
                        requesting = s.requesting - event.peer,
                        pending = s.pending.filterNot { it.peer == event.peer },
                        connected = s.connected.filterNot { it.peer == event.peer } +
                            ConnectedPeer(event.peer, name, connectedAtMs = clockMs()),
                        linkLostAtMs = null,
                    )
                }
                log("Connected to $name")
                val me = identity()
                send(event.peer, linkFrame(FrameType.HELLO, HelloPayload(me.displayName).encode()))
                ping(event.peer)
                ensureKeepAlive()
            }

            is TransportEvent.ConnectionFailed -> {
                log("Connection with ${nameOf(event.peer)} failed: ${event.reason}")
                _state.update { s ->
                    s.copy(
                        requesting = s.requesting - event.peer,
                        pending = s.pending.filterNot { it.peer == event.peer },
                    )
                }
            }

            is TransportEvent.Disconnected -> {
                log("Link to ${nameOf(event.peer)} closed")
                _state.update { s ->
                    s.copy(connected = s.connected.filterNot { it.peer == event.peer }, linkLostAtMs = clockMs())
                }
            }

            is TransportEvent.PayloadReceived -> onPayload(event.peer, event.bytes)
        }
    }

    private suspend fun onPayload(peer: PeerId, bytes: ByteArray) {
        val now = clockMs()
        val frame = when (val decoded = FrameCodec.decode(bytes)) {
            is DecodeResult.Ok -> decoded.frame
            is DecodeResult.Error -> {
                log("Dropped frame from ${nameOf(peer)}: ${decoded.reason}")
                return
            }
        }
        when (frame.type) {
            FrameType.HELLO -> {
                val hello = HelloPayload.decode(frame.payload)
                if (hello == null) {
                    log("Malformed HELLO from ${nameOf(peer)}")
                    return
                }
                updatePeer(peer) { it.copy(nodeId = frame.sourceId, displayName = hello.displayName) }
                log("HELLO from ${hello.displayName} (node ${frame.sourceId.toULong().toString(16)})")
            }

            FrameType.PING ->
                send(peer, linkFrame(FrameType.PONG, PongPayload(frame.sequence, frame.timestampMs, nowTruncated()).encode()))

            FrameType.PONG -> {
                val pong = PongPayload.decode(frame.payload) ?: return
                val sentAt = pong.pingTimestampMs
                val rtt = (nowTruncated() - sentAt).toLong()
                // Remote clock minus local clock, assuming a symmetric path.
                val offset = pong.responderTimeMs?.let { (it - (sentAt + (rtt / 2).toUInt())).toInt().toLong() }
                updatePeer(peer) {
                    it.copy(lastRttMs = rtt, pongsReceived = it.pongsReceived + 1, clockOffsetMs = offset ?: it.clockOffsetMs)
                }
            }

            FrameType.BYE -> log("${nameOf(peer)} is leaving")

            else -> _frames.emit(ReceivedFrame(peer, frame, bytes, now))
        }
    }

    private fun ensureKeepAlive() {
        if (keepAliveJob?.isActive == true || keepAliveMs <= 0) return
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(keepAliveMs)
                val peers = _state.value.connected
                if (peers.isEmpty()) break
                peers.forEach { ping(it.peer) }
            }
        }
    }

    private suspend fun linkFrame(type: FrameType, payload: ByteArray = Frame.EMPTY): Frame =
        newFrame(type, NO_SESSION, payload, hopLimit = 0)

    private fun nowTruncated(): UInt = clockMs().toUInt()

    private fun updatePeer(peer: PeerId, transform: (ConnectedPeer) -> ConnectedPeer) {
        _state.update { s -> s.copy(connected = s.connected.map { if (it.peer == peer) transform(it) else it }) }
    }

    private fun nameOf(peer: PeerId): String {
        val s = _state.value
        return s.connected.firstOrNull { it.peer == peer }?.let { it.displayName ?: it.endpointName }
            ?: s.pending.firstOrNull { it.peer == peer }?.name
            ?: s.discovered.firstOrNull { it.peer == peer }?.name
            ?: peer.value
    }

    fun log(message: String) {
        _state.update { it.copy(log = (it.log + LogEntry(clockMs(), message)).takeLast(MAX_LOG)) }
    }

    companion object {
        /** Link-level frames before a session exists. */
        const val NO_SESSION = 0L
        private const val MAX_LOG = 200
    }
}
