package com.bluecom.transport.nearby

import android.content.Context
import com.bluecom.transport.PeerId
import com.bluecom.transport.Topology
import com.bluecom.transport.Transport
import com.bluecom.transport.TransportCapabilities
import com.bluecom.transport.TransportEvent
import com.bluecom.transport.TransportKind
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await

/**
 * [Transport] backed by Google Play services Nearby Connections. Nearby picks the physical medium
 * itself (Bluetooth, BLE, Wi-Fi hotspot / LAN) and can upgrade bandwidth after connecting; it needs
 * no internet access but does require Google Play services on the device.
 *
 * Every payload is sent as a BYTES payload, which Nearby delivers reliably and in order.
 */
class NearbyTransport(
    private val context: Context,
    private val client: ConnectionsClient,
    private val strategy: Strategy = Strategy.P2P_CLUSTER,
    private val serviceId: String = DEFAULT_SERVICE_ID,
) : Transport {

    override val kind = TransportKind.NEARBY_CONNECTIONS

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            emit(TransportEvent.PayloadReceived(PeerId(endpointId), bytes))
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            emit(
                TransportEvent.ConnectionInitiated(
                    peer = PeerId(endpointId),
                    name = info.endpointName,
                    authDigits = info.authenticationDigits,
                    incoming = info.isIncomingConnection,
                ),
            )
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val code = resolution.status.statusCode
            emit(
                if (code == ConnectionsStatusCodes.STATUS_OK) {
                    TransportEvent.Connected(PeerId(endpointId))
                } else {
                    TransportEvent.ConnectionFailed(PeerId(endpointId), statusName(code))
                },
            )
        }

        override fun onDisconnected(endpointId: String) {
            emit(TransportEvent.Disconnected(PeerId(endpointId)))
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId == serviceId) emit(TransportEvent.PeerFound(PeerId(endpointId), info.endpointName))
        }

        override fun onEndpointLost(endpointId: String) {
            emit(TransportEvent.PeerLost(PeerId(endpointId)))
        }
    }

    override fun capabilities(): TransportCapabilities {
        val gms = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        return TransportCapabilities(
            kind = kind,
            available = gms == ConnectionResult.SUCCESS,
            unavailableReason = if (gms == ConnectionResult.SUCCESS) {
                null
            } else {
                "Google Play services unavailable (${GoogleApiAvailability.getInstance().getErrorString(gms)})"
            },
            maxPayloadBytes = ConnectionsClient.MAX_BYTES_DATA_SIZE,
            supportsUnreliableDelivery = false,
            topologies = when (strategy) {
                Strategy.P2P_STAR -> setOf(Topology.STAR)
                Strategy.P2P_POINT_TO_POINT -> setOf(Topology.POINT_TO_POINT)
                else -> setOf(Topology.CLUSTER)
            },
        )
    }

    override suspend fun startAdvertising(localName: String): Result<Unit> = call {
        client.startAdvertising(
            localName,
            serviceId,
            lifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(strategy).build(),
        ).await()
    }

    override suspend fun stopAdvertising() = client.stopAdvertising()

    override suspend fun startDiscovery(): Result<Unit> = call {
        client.startDiscovery(
            serviceId,
            discoveryCallback,
            DiscoveryOptions.Builder().setStrategy(strategy).build(),
        ).await()
    }

    override suspend fun stopDiscovery() = client.stopDiscovery()

    override suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit> = call {
        client.requestConnection(localName, peer.value, lifecycleCallback).await()
    }

    override suspend fun acceptConnection(peer: PeerId): Result<Unit> = call {
        client.acceptConnection(peer.value, payloadCallback).await()
    }

    override suspend fun rejectConnection(peer: PeerId): Result<Unit> = call {
        client.rejectConnection(peer.value).await()
    }

    override suspend fun disconnect(peer: PeerId) = client.disconnectFromEndpoint(peer.value)

    override suspend fun send(peer: PeerId, bytes: ByteArray): Result<Unit> = call {
        require(bytes.size <= ConnectionsClient.MAX_BYTES_DATA_SIZE) { "payload exceeds Nearby BYTES limit" }
        client.sendPayload(peer.value, Payload.fromBytes(bytes)).await()
    }

    override suspend fun stopAll() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    private fun emit(event: TransportEvent) {
        _events.tryEmit(event)
    }

    private suspend fun call(block: suspend () -> Unit): Result<Unit> = try {
        block()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        // Starting what is already running is not a failure (the lobby can resume and compose in one frame).
        if (e.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING || e.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
            Result.success(Unit)
        } else {
            Result.failure(NearbyException(e.statusCode, statusName(e.statusCode)))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun statusName(code: Int): String = ConnectionsStatusCodes.getStatusCodeString(code)

    companion object {
        const val DEFAULT_SERVICE_ID = "com.bluecom.app.link.v1"
        private const val EVENT_BUFFER = 256
    }
}

class NearbyException(val statusCode: Int, message: String) : Exception(message)
