package com.bluecom.app.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.aware.WifiAwareManager
import android.os.Build
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class Support { YES, NO, UNKNOWN, NOT_APPLICABLE }

private enum class LeAudioQuery { SUPPORTED, BROADCAST_SOURCE, BROADCAST_ASSISTANT }

data class DeviceCapabilityReport(
    val sdkInt: Int,
    val release: String,
    val manufacturer: String,
    val model: String,
    val playServices: Support,
    val bluetooth: Support,
    val bluetoothEnabled: Support,
    val ble: Support,
    val bleMultipleAdvertisement: Support,
    val leAudio: Support,
    val leAudioBroadcastSource: Support,
    val leAudioBroadcastAssistant: Support,
    val wifiDirect: Support,
    val wifiAware: Support,
    val wifiAwareAvailable: Support,
    val locationEnabled: Support,
)

/** Reads radio support from the platform. Nothing here is estimated or inferred from the model name. */
@Singleton
class DeviceCapabilities @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val packageManager = context.packageManager

    fun report(): DeviceCapabilityReport {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val adapterOn = safe { adapter?.isEnabled }
        return DeviceCapabilityReport(
            sdkInt = Build.VERSION.SDK_INT,
            release = Build.VERSION.RELEASE,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            playServices = (GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS).toSupport(),
            bluetooth = feature(PackageManager.FEATURE_BLUETOOTH),
            bluetoothEnabled = if (adapter == null) Support.NOT_APPLICABLE else adapterOn.toSupport(),
            ble = feature(PackageManager.FEATURE_BLUETOOTH_LE),
            bleMultipleAdvertisement = if (adapterOn == true) {
                safe { adapter?.isMultipleAdvertisementSupported }.toSupport()
            } else {
                Support.UNKNOWN
            },
            leAudio = leAudio(adapter, adapterOn, LeAudioQuery.SUPPORTED),
            leAudioBroadcastSource = leAudio(adapter, adapterOn, LeAudioQuery.BROADCAST_SOURCE),
            leAudioBroadcastAssistant = leAudio(adapter, adapterOn, LeAudioQuery.BROADCAST_ASSISTANT),
            wifiDirect = feature(PackageManager.FEATURE_WIFI_DIRECT),
            wifiAware = feature(PackageManager.FEATURE_WIFI_AWARE),
            wifiAwareAvailable = if (packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) {
                safe { context.getSystemService(WifiAwareManager::class.java)?.isAvailable }.toSupport()
            } else {
                Support.NOT_APPLICABLE
            },
            locationEnabled = context.getSystemService(LocationManager::class.java)
                ?.let { LocationManagerCompat.isLocationEnabled(it) }.toSupport(),
        )
    }

    private fun feature(name: String) = packageManager.hasSystemFeature(name).toSupport()

    /** LE Audio queries exist from Android 13 and only answer while Bluetooth is on. */
    private fun leAudio(adapter: BluetoothAdapter?, adapterOn: Boolean?, query: LeAudioQuery): Support {
        if (adapter == null) return Support.NOT_APPLICABLE
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Support.NO
        if (adapterOn != true) return Support.UNKNOWN
        val status = safe {
            when (query) {
                LeAudioQuery.SUPPORTED -> adapter.isLeAudioSupported()
                LeAudioQuery.BROADCAST_SOURCE -> adapter.isLeAudioBroadcastSourceSupported()
                LeAudioQuery.BROADCAST_ASSISTANT -> adapter.isLeAudioBroadcastAssistantSupported()
            }
        }
        return when (status) {
            BluetoothStatusCodes.FEATURE_SUPPORTED -> Support.YES
            BluetoothStatusCodes.FEATURE_NOT_SUPPORTED -> Support.NO
            else -> Support.UNKNOWN
        }
    }

    @SuppressLint("MissingPermission")
    private inline fun <T> safe(block: () -> T?): T? = try {
        block()
    } catch (_: SecurityException) {
        null
    }

    private fun Boolean?.toSupport() = when (this) {
        true -> Support.YES
        false -> Support.NO
        null -> Support.UNKNOWN
    }
}
