package com.bluecom.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.annotation.RequiresApi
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Bluetooth Low Energy transport: BLE 5 extended advertising for discovery (service data carries
 * the L2CAP PSM and the advertised name) and L2CAP connection-oriented channels for data.
 *
 * Requires Android 10+ (L2CAP CoC API) and a controller with extended advertising. Throughput is
 * enough for low-bitrate Opus over one or two hops; it shares airtime with Bluetooth headsets.
 */
@SuppressLint("MissingPermission")
class BleTransport(private val context: Context) : Transport {
    override val kind = TransportKind.BLE

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val links = StreamLinks { _events.tryEmit(it) }
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private class Seen(val device: BluetoothDevice, val psm: Int, val name: String, var lastSeenMs: Long)

    private val seen = ConcurrentHashMap<String, Seen>()
    @Volatile private var localName = ""
    @Volatile private var server: BluetoothServerSocket? = null
    private var advertisingSet: AdvertisingSetCallback? = null
    private var scanCallback: ScanCallback? = null
    private var lostJob: Job? = null

    override fun capabilities(): TransportCapabilities {
        val reason = unavailableReason()
        return TransportCapabilities(
            kind = kind,
            available = reason == null,
            unavailableReason = reason,
            maxPayloadBytes = 64 * 1024,
            supportsUnreliableDelivery = false,
            topologies = setOf(Topology.CLUSTER),
        )
    }

    private fun unavailableReason(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Needs Android 10 or newer"
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return "No Bluetooth Low Energy"
        val a = adapter ?: return "No Bluetooth adapter"
        if (!runCatching { a.isEnabled }.getOrDefault(false)) return "Bluetooth is off"
        if (!a.isLeExtendedAdvertisingSupported) return "Bluetooth controller lacks extended advertising"
        return null
    }

    override suspend fun startAdvertising(localName: String): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Result.failure(IllegalStateException("Needs Android 10 or newer"))
        return advertise(localName)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun advertise(localName: String): Result<Unit> = runCatching {
        unavailableReason()?.let { throw IllegalStateException(it) }
        val a = adapter!!
        this.localName = localName
        stopAdvertising()
        val socket = a.listenUsingInsecureL2capChannel()
        server = socket
        thread(name = "bluecom-ble-server", isDaemon = true) {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                links.attach(PeerId(client.remoteDevice.address), client.inputStream, client.outputStream, client, incoming = true, localName = this.localName)
            }
        }
        val advertiser = a.bluetoothLeAdvertiser ?: throw IllegalStateException("BLE advertising unavailable")
        val maxData = a.leMaximumAdvertisingDataLength
        val nameBytes = localName.toByteArray(Charsets.UTF_8).let { it.copyOf(minOf(it.size, maxData - SERVICE_DATA_OVERHEAD)) }
        val payload = byteArrayOf((socket.psm shr 8).toByte(), socket.psm.toByte()) + nameBytes
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(false)
            .setConnectable(true)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
            .build()
        val data = AdvertiseData.Builder().addServiceData(ParcelUuid(SERVICE_UUID), payload).build()
        startSet(advertiser, parameters, data).getOrThrow()
    }

    private suspend fun startSet(advertiser: BluetoothLeAdvertiser, parameters: AdvertisingSetParameters, data: AdvertiseData): Result<Unit> =
        withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { cont ->
                val callback = object : AdvertisingSetCallback() {
                    override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                        if (!cont.isActive) return
                        cont.resume(
                            if (status == ADVERTISE_SUCCESS) Result.success(Unit)
                            else Result.failure(IOException("BLE advertising failed ($status)")),
                        )
                    }
                }
                advertisingSet = callback
                advertiser.startAdvertisingSet(parameters, data, null, null, null, callback)
            }
        } ?: Result.failure(IOException("BLE advertising timed out"))

    override suspend fun stopAdvertising() {
        advertisingSet?.let { cb -> runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(cb) } }
        advertisingSet = null
        runCatching { server?.close() }
        server = null
    }

    override suspend fun startDiscovery(): Result<Unit> = runCatching {
        unavailableReason()?.let { throw IllegalStateException(it) }
        val scanner = adapter?.bluetoothLeScanner ?: throw IllegalStateException("BLE scanning unavailable")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = onResult(result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::onResult)
            override fun onScanFailed(errorCode: Int) = Unit
        }
        scanCallback?.let { runCatching { scanner.stopScan(it) } }
        scanCallback = callback
        val settings = ScanSettings.Builder()
            .setLegacy(false)
            .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)
        lostJob?.cancel()
        lostJob = scope.launch {
            while (isActive) {
                delay(LOST_CHECK_MS)
                val now = SystemClock.elapsedRealtime()
                seen.entries.filter { now - it.value.lastSeenMs > LOST_AFTER_MS }.forEach { (address, _) ->
                    seen.remove(address)
                    _events.tryEmit(TransportEvent.PeerLost(PeerId(address)))
                }
            }
        }
    }

    private fun onResult(result: ScanResult) {
        val data = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID)) ?: return
        if (data.size < 2) return
        val psm = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        val name = String(data, 2, data.size - 2, Charsets.UTF_8)
        val address = result.device.address
        val previous = seen[address]
        seen[address] = Seen(result.device, psm, name, SystemClock.elapsedRealtime())
        if (previous == null || previous.name != name) _events.tryEmit(TransportEvent.PeerFound(PeerId(address), name))
    }

    override suspend fun stopDiscovery() {
        lostJob?.cancel()
        lostJob = null
        scanCallback?.let { cb -> runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) } }
        scanCallback = null
    }

    override suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Result.failure(IllegalStateException("Needs Android 10"))
        val target = seen[peer.value] ?: return Result.failure(IllegalStateException("Peer not in range"))
        this.localName = localName
        thread(name = "bluecom-ble-connect", isDaemon = true) {
            try {
                val socket = target.device.createInsecureL2capChannel(target.psm)
                socket.connect()
                links.attach(peer, socket.inputStream, socket.outputStream, socket, incoming = false, localName = localName)
            } catch (e: IOException) {
                _events.tryEmit(TransportEvent.ConnectionFailed(peer, e.message ?: "L2CAP connect failed"))
            }
        }
        return Result.success(Unit)
    }

    override suspend fun acceptConnection(peer: PeerId) = links.accept(peer)
    override suspend fun rejectConnection(peer: PeerId) = links.reject(peer)
    override suspend fun disconnect(peer: PeerId) = links.disconnect(peer)
    override suspend fun send(peer: PeerId, bytes: ByteArray) = links.send(peer, bytes)

    override suspend fun stopAll() {
        links.closeAll()
        stopDiscovery()
        stopAdvertising()
        seen.clear()
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6b0c4d2e-8a51-4f37-9a5e-2f1b7c3d9e40")

        /** AD structure header (2) + 128-bit UUID (16) + PSM (2). */
        private const val SERVICE_DATA_OVERHEAD = 20
        private const val LOST_CHECK_MS = 5_000L
        private const val LOST_AFTER_MS = 15_000L
    }
}
