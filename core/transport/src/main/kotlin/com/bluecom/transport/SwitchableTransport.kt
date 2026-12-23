package com.bluecom.transport

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest

/** User preference for the link technology. AUTO picks the first available in [AUTO_ORDER]. */
enum class TransportPreference { AUTO, NEARBY, WIFI_DIRECT, BLE }

/**
 * Presents several transports as one and routes every call to the selected one. Switching is only
 * allowed while idle (the caller checks), so a running session is never moved silently.
 */
class SwitchableTransport(
    private val transports: Map<TransportKind, Transport>,
    initial: TransportKind,
) : Transport {
    private val _selected = MutableStateFlow(initial)
    val selected: StateFlow<TransportKind> = _selected.asStateFlow()

    private val current: Transport get() = transports.getValue(_selected.value)

    override val kind: TransportKind get() = _selected.value

    @OptIn(ExperimentalCoroutinesApi::class)
    override val events: Flow<TransportEvent> = _selected.flatMapLatest { transports.getValue(it).events }

    val installed: Set<TransportKind> get() = transports.keys

    fun capabilitiesOf(kind: TransportKind): TransportCapabilities? = transports[kind]?.capabilities()

    /** Resolves a preference to a concrete transport, or null if none is usable on this device. */
    fun resolve(preference: TransportPreference): TransportKind? {
        val wanted = when (preference) {
            TransportPreference.AUTO -> return AUTO_ORDER.firstOrNull { transports[it]?.capabilities()?.available == true }
            TransportPreference.NEARBY -> TransportKind.NEARBY_CONNECTIONS
            TransportPreference.WIFI_DIRECT -> TransportKind.WIFI_DIRECT
            TransportPreference.BLE -> TransportKind.BLE
        }
        return wanted.takeIf { transports[it]?.capabilities()?.available == true }
    }

    suspend fun select(kind: TransportKind) {
        if (kind == _selected.value || kind !in transports) return
        current.stopAll()
        _selected.value = kind
    }

    override fun capabilities() = current.capabilities()
    override suspend fun startAdvertising(localName: String) = current.startAdvertising(localName)
    override suspend fun stopAdvertising() = current.stopAdvertising()
    override suspend fun startDiscovery() = current.startDiscovery()
    override suspend fun stopDiscovery() = current.stopDiscovery()
    override suspend fun requestConnection(peer: PeerId, localName: String) = current.requestConnection(peer, localName)
    override suspend fun acceptConnection(peer: PeerId) = current.acceptConnection(peer)
    override suspend fun rejectConnection(peer: PeerId) = current.rejectConnection(peer)
    override suspend fun disconnect(peer: PeerId) = current.disconnect(peer)
    override suspend fun send(peer: PeerId, bytes: ByteArray) = current.send(peer, bytes)
    override suspend fun stopAll() = current.stopAll()

    companion object {
        val AUTO_ORDER = listOf(TransportKind.NEARBY_CONNECTIONS, TransportKind.WIFI_DIRECT, TransportKind.BLE)
    }
}
