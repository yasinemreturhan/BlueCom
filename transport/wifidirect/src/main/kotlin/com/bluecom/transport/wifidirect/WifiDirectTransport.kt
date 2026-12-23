package com.bluecom.transport.wifidirect

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Looper
import androidx.core.content.ContextCompat
import com.bluecom.transport.PeerId
import com.bluecom.transport.StreamLinks
import com.bluecom.transport.Topology
import com.bluecom.transport.Transport
import com.bluecom.transport.TransportCapabilities
import com.bluecom.transport.TransportEvent
import com.bluecom.transport.TransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Wi-Fi Direct transport for phones without Google Play services.
 *
 * - The advertising phone creates a P2P group (becomes Group Owner) and publishes a DNS-SD service
 *   whose TXT record carries the advertised name; it accepts TCP connections on [PORT].
 * - Discovering phones browse DNS-SD; connecting joins the group as a client and opens a TCP socket
 *   to the Group Owner.
 *
 * Limits: the system may show an invitation dialog on first connection; a phone can only be in one
 * group, so this transport supports a single-hop star (no relays); the group client limit is set by
 * the Wi-Fi chipset and must be measured.
 */
@SuppressLint("MissingPermission")
class WifiDirectTransport(private val context: Context) : Transport {
    override val kind = TransportKind.WIFI_DIRECT

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val links = StreamLinks { _events.tryEmit(it) }
    private val manager: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    private val channel: WifiP2pManager.Channel? by lazy { manager?.initialize(context, Looper.getMainLooper(), null) }

    private val discovered = ConcurrentHashMap<String, String>()
    @Volatile private var localName = ""
    @Volatile private var server: ServerSocket? = null
    @Volatile private var pendingOutgoing: PeerId? = null
    private var discoveryJob: Job? = null
    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) return
            val ch = channel ?: return
            manager?.requestConnectionInfo(ch) { info -> onConnectionInfo(info) }
        }
    }

    override fun capabilities(): TransportCapabilities {
        val supported = manager != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        return TransportCapabilities(
            kind = kind,
            available = supported,
            unavailableReason = if (supported) null else "Wi-Fi Direct not supported on this device",
            maxPayloadBytes = 64 * 1024,
            supportsUnreliableDelivery = false,
            topologies = setOf(Topology.STAR),
        )
    }

    override suspend fun startAdvertising(localName: String): Result<Unit> {
        val m = manager ?: return unsupported()
        val ch = channel ?: return unsupported()
        this.localName = localName
        ensureReceiver()
        return runCatching {
            startServer()
            action { m.clearLocalServices(ch, it) }
            val service = WifiP2pDnsSdServiceInfo.newInstance(INSTANCE, SERVICE_TYPE, mapOf(TXT_NAME to localName))
            action { m.addLocalService(ch, service, it) }.getOrThrow()
            // BUSY/ERROR here usually means a group already exists, which is fine.
            action { m.createGroup(ch, it) }.let { }
        }
    }

    override suspend fun stopAdvertising() {
        val m = manager ?: return
        val ch = channel ?: return
        action { m.clearLocalServices(ch, it) }
        if (links.connectedPeers.isEmpty()) {
            stopServer()
            action { m.removeGroup(ch, it) }
        }
    }

    override suspend fun startDiscovery(): Result<Unit> {
        val m = manager ?: return unsupported()
        val ch = channel ?: return unsupported()
        ensureReceiver()
        m.setDnsSdResponseListeners(
            ch,
            { _, _, _ -> },
            { fullDomain, record, device ->
                if (!fullDomain.contains(SERVICE_TYPE.substringBefore('.'), ignoreCase = true)) return@setDnsSdResponseListeners
                val name = record[TXT_NAME] ?: return@setDnsSdResponseListeners
                if (discovered.put(device.deviceAddress, name) != name) {
                    _events.tryEmit(TransportEvent.PeerFound(PeerId(device.deviceAddress), name))
                }
            },
        )
        action { m.clearServiceRequests(ch, it) }
        val added = action { m.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(), it) }
        if (added.isFailure) return added
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            // Service discovery stops on its own after a while; keep re-arming it.
            while (isActive) {
                action { m.discoverServices(ch, it) }
                delay(DISCOVERY_REFRESH_MS)
            }
        }
        return Result.success(Unit)
    }

    override suspend fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        val m = manager ?: return
        val ch = channel ?: return
        action { m.clearServiceRequests(ch, it) }
        action { m.stopPeerDiscovery(ch, it) }
    }

    override suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit> {
        val m = manager ?: return unsupported()
        val ch = channel ?: return unsupported()
        this.localName = localName
        ensureReceiver()
        val config = WifiP2pConfig().apply {
            deviceAddress = peer.value
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0
        }
        pendingOutgoing = peer
        return action { m.connect(ch, config, it) }.onFailure { pendingOutgoing = null }
    }

    override suspend fun acceptConnection(peer: PeerId) = links.accept(peer)
    override suspend fun rejectConnection(peer: PeerId) = links.reject(peer)
    override suspend fun disconnect(peer: PeerId) = links.disconnect(peer)
    override suspend fun send(peer: PeerId, bytes: ByteArray) = links.send(peer, bytes)

    override suspend fun stopAll() {
        links.closeAll()
        stopDiscovery()
        stopServer()
        val m = manager ?: return
        val ch = channel ?: return
        action { m.clearLocalServices(ch, it) }
        action { m.cancelConnect(ch, it) }
        action { m.removeGroup(ch, it) }
        pendingOutgoing = null
    }

    private fun onConnectionInfo(info: WifiP2pInfo) {
        val peer = pendingOutgoing ?: return
        if (!info.groupFormed || info.isGroupOwner) return
        val owner = info.groupOwnerAddress ?: return
        pendingOutgoing = null
        thread(name = "bluecom-p2p-connect", isDaemon = true) {
            try {
                val socket = Socket()
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(owner, PORT), CONNECT_TIMEOUT_MS)
                links.attach(peer, socket.getInputStream(), socket.getOutputStream(), socket, incoming = false, localName = localName)
            } catch (e: IOException) {
                _events.tryEmit(TransportEvent.ConnectionFailed(peer, e.message ?: "socket failed"))
            }
        }
    }

    private fun startServer() {
        if (server != null) return
        val socket = ServerSocket(PORT).apply { reuseAddress = true }
        server = socket
        thread(name = "bluecom-p2p-server", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                client.tcpNoDelay = true
                val peer = PeerId("ip:${client.inetAddress.hostAddress}:${client.port}")
                links.attach(peer, client.getInputStream(), client.getOutputStream(), client, incoming = true, localName = localName)
            }
        }
    }

    private fun stopServer() {
        runCatching { server?.close() }
        server = null
    }

    private fun ensureReceiver() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private suspend fun action(call: (WifiP2pManager.ActionListener) -> Unit): Result<Unit> =
        suspendCancellableCoroutine { cont ->
            try {
                call(object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (cont.isActive) cont.resume(Result.success(Unit))
                    }

                    override fun onFailure(reason: Int) {
                        if (cont.isActive) cont.resume(Result.failure(IOException("Wi-Fi Direct error: ${reasonName(reason)}")))
                    }
                })
            } catch (e: SecurityException) {
                if (cont.isActive) cont.resume(Result.failure(e))
            }
        }

    private fun unsupported(): Result<Unit> = Result.failure(IllegalStateException("Wi-Fi Direct not supported"))

    private fun reasonName(reason: Int) = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
        WifiP2pManager.BUSY -> "busy"
        WifiP2pManager.NO_SERVICE_REQUESTS -> "no service requests"
        else -> "error"
    }

    companion object {
        const val PORT = 47_011
        private const val INSTANCE = "BlueCom"
        private const val SERVICE_TYPE = "_bluecom._tcp"
        private const val TXT_NAME = "n"
        private const val DISCOVERY_REFRESH_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 10_000
    }
}
