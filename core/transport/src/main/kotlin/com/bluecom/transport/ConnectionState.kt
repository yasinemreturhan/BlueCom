package com.bluecom.transport

data class LocalIdentity(val nodeId: Long, val displayName: String)

data class DiscoveredPeer(val peer: PeerId, val name: String)

data class PendingConnection(
    val peer: PeerId,
    val name: String,
    val authDigits: String,
    val incoming: Boolean,
)

data class ConnectedPeer(
    val peer: PeerId,
    val endpointName: String,
    val connectedAtMs: Long,
    /** Filled in once the remote HELLO arrives. */
    val nodeId: Long? = null,
    val displayName: String? = null,
    /** Last measured application-level round-trip time; null until a PING/PONG completes. */
    val lastRttMs: Long? = null,
    val pingsSent: Int = 0,
    val pongsReceived: Int = 0,
    /** Estimated remote clock minus local clock (ms), from the latest PONG. */
    val clockOffsetMs: Long? = null,
)

data class LogEntry(val atMs: Long, val message: String)

data class ConnectionState(
    val transport: TransportCapabilities? = null,
    val advertising: Boolean = false,
    val discovering: Boolean = false,
    val discovered: List<DiscoveredPeer> = emptyList(),
    /** Outgoing requests we started that have not reached ConnectionInitiated yet. */
    val requesting: Set<PeerId> = emptySet(),
    val pending: List<PendingConnection> = emptyList(),
    val connected: List<ConnectedPeer> = emptyList(),
    val advertisedName: String? = null,
    /** Set when a link drops without a local disconnect; cleared by the next successful connection. */
    val linkLostAtMs: Long? = null,
    val log: List<LogEntry> = emptyList(),
)
