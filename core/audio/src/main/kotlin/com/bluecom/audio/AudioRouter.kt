package com.bluecom.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RouteType { SPEAKER, EARPIECE, WIRED_HEADSET, BLUETOOTH, USB, OTHER }

data class AudioRoute(val id: Int, val type: RouteType, val name: String)

/**
 * Communication-mode audio routing, focus and headset events. Uses setCommunicationDevice on
 * Android 12+ and the legacy speakerphone/SCO switches below that.
 */
@Suppress("DEPRECATION")
class AudioRouter(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private val _routes = MutableStateFlow<List<AudioRoute>>(emptyList())
    val routes: StateFlow<List<AudioRoute>> = _routes.asStateFlow()

    private val _selected = MutableStateFlow<AudioRoute?>(null)
    val selected: StateFlow<AudioRoute?> = _selected.asStateFlow()

    private var focusRequest: AudioFocusRequest? = null
    private var previousMode = AudioManager.MODE_NORMAL
    private var active = false
    private var preferredType: RouteType? = null

    var onFocusLost: (() -> Unit)? = null
    var onHeadsetUnplugged: (() -> Unit)? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshAndApply()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshAndApply()
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onHeadsetUnplugged?.invoke()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onFocusLost?.invoke()
    }

    /** Enters communication mode for the duration of a session. Returns false if focus was denied (e.g. a call). */
    fun activate(): Boolean {
        if (active) return true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener, handler)
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusRequest = request
        previousMode = audioManager.mode
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.registerAudioDeviceCallback(deviceCallback, handler)
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        active = true
        refreshAndApply()
        return true
    }

    fun deactivate() {
        if (!active) return
        active = false
        runCatching { context.unregisterReceiver(noisyReceiver) }
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            audioManager.isSpeakerphoneOn = false
            if (audioManager.isBluetoothScoOn) audioManager.stopBluetoothSco()
        }
        audioManager.mode = previousMode
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        _selected.value = null
    }

    fun select(route: AudioRoute) {
        preferredType = route.type
        apply(route)
    }

    private fun refreshAndApply() {
        val available = currentRoutes()
        _routes.value = available
        if (!active) return
        val current = _selected.value
        val target = available.firstOrNull { it.type == preferredType }
            ?: current?.takeIf { c -> available.any { it.id == c.id } }
            ?: defaultRoute(available)
        if (target != null && target != current) apply(target)
    }

    /** External audio devices win; otherwise loudspeaker, as expected from a walkie-talkie. */
    private fun defaultRoute(available: List<AudioRoute>): AudioRoute? =
        available.firstOrNull { it.type == RouteType.BLUETOOTH }
            ?: available.firstOrNull { it.type == RouteType.WIRED_HEADSET || it.type == RouteType.USB }
            ?: available.firstOrNull { it.type == RouteType.SPEAKER }
            ?: available.firstOrNull()

    private fun apply(route: AudioRoute) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val device = audioManager.availableCommunicationDevices.firstOrNull { it.id == route.id } ?: return
            if (!audioManager.setCommunicationDevice(device)) return
        } else {
            when (route.type) {
                RouteType.SPEAKER -> {
                    if (audioManager.isBluetoothScoOn) audioManager.stopBluetoothSco()
                    audioManager.isSpeakerphoneOn = true
                }
                RouteType.BLUETOOTH -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.startBluetoothSco()
                    audioManager.isBluetoothScoOn = true
                }
                else -> {
                    if (audioManager.isBluetoothScoOn) audioManager.stopBluetoothSco()
                    audioManager.isSpeakerphoneOn = false
                }
            }
        }
        _selected.value = route
    }

    private fun currentRoutes(): List<AudioRoute> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices.map { AudioRoute(it.id, typeOf(it.type), it.productName?.toString().orEmpty()) }
        } else {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            buildList {
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { add(AudioRoute(it.id, RouteType.SPEAKER, "")) }
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }?.let { add(AudioRoute(it.id, RouteType.EARPIECE, "")) }
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES }
                    ?.let { add(AudioRoute(it.id, RouteType.WIRED_HEADSET, it.productName?.toString().orEmpty())) }
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    ?.let { add(AudioRoute(it.id, RouteType.BLUETOOTH, it.productName?.toString().orEmpty())) }
            }
        }.distinctBy { it.type to it.name }

    private fun typeOf(type: Int): RouteType = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteType.SPEAKER
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteType.EARPIECE
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> RouteType.WIRED_HEADSET
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> RouteType.BLUETOOTH
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> RouteType.USB
        else -> RouteType.OTHER
    }
}
