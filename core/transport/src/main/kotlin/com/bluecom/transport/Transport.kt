package com.bluecom.transport

import kotlinx.coroutines.flow.Flow

/** Transport-scoped peer handle (e.g. a Nearby endpoint id). Not stable across reconnects. */
@JvmInline
value class PeerId(val value: String)

enum class TransportKind {
    NEARBY_CONNECTIONS,
    WIFI_DIRECT,
    BLUETOOTH_CLASSIC,
    BLE,
    WIFI_AWARE,
}

enum class Topology {
    /** One-to-one link. */
    POINT_TO_POINT,

    /** One hub, many spokes. Suited to Tour Guide. */
    STAR,

    /** Any device may connect to any other. Suited to Walkie-Talkie and relay. */
    CLUSTER,
}

data class TransportCapabilities(
    val kind: TransportKind,
    val available: Boolean,
    val unavailableReason: String? = null,
    val maxPayloadBytes: Int,
    /** False when every payload is delivered reliably and in order (no datagram mode). */
    val supportsUnreliableDelivery: Boolean,
    val topologies: Set<Topology>,
)

sealed interface TransportEvent {
    data class PeerFound(val peer: PeerId, val name: String) : TransportEvent
    data class PeerLost(val peer: PeerId) : TransportEvent

    /**
     * A connection is pending on both sides. [authDigits] is a short code derived from the link's
     * key exchange; both users can compare it out of band to detect a man in the middle.
     */
    data class ConnectionInitiated(
        val peer: PeerId,
        val name: String,
        val authDigits: String,
        val incoming: Boolean,
    ) : TransportEvent

    data class Connected(val peer: PeerId) : TransportEvent
    data class ConnectionFailed(val peer: PeerId, val reason: String) : TransportEvent
    data class Disconnected(val peer: PeerId) : TransportEvent
    data class PayloadReceived(val peer: PeerId, val bytes: ByteArray) : TransportEvent
}

/**
 * A device-to-device link layer. Implementations own discovery, link setup and raw byte delivery
 * only; framing, sessions, audio and security live above this interface.
 */
interface Transport {
    val kind: TransportKind

    val events: Flow<TransportEvent>

    fun capabilities(): TransportCapabilities

    suspend fun startAdvertising(localName: String): Result<Unit>
    suspend fun stopAdvertising()

    suspend fun startDiscovery(): Result<Unit>
    suspend fun stopDiscovery()

    suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit>
    suspend fun acceptConnection(peer: PeerId): Result<Unit>
    suspend fun rejectConnection(peer: PeerId): Result<Unit>
    suspend fun disconnect(peer: PeerId)

    suspend fun send(peer: PeerId, bytes: ByteArray): Result<Unit>

    /** Stops advertising and discovery and drops every link. */
    suspend fun stopAll()
}
