package com.bluecom.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.bluecom.media.AudioPacket
import com.bluecom.media.AudioProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioEngineState(
    val active: Boolean = false,
    val transmitting: Boolean = false,
    val micLevel: Float = 0f,
    val effects: CaptureEffects? = null,
    val outputLatencyMs: Int = 0,
    val error: String? = null,
)

/**
 * UI-independent audio engine: capture/encode for transmission, and per-sender jitter buffering,
 * decoding, mixing and playback for reception. Thread-safe entry points.
 */
class AudioEngine(private val context: Context) {
    val router = AudioRouter(context)

    private val playback = AudioPlayback(onError = ::reportError)
    private var capture: AudioCapture? = null

    private val _state = MutableStateFlow(AudioEngineState())
    val state: StateFlow<AudioEngineState> = _state.asStateFlow()

    var playbackGain: Float
        get() = playback.gain
        set(value) { playback.gain = value.coerceIn(0f, 2f) }

    var playbackMuted: Boolean
        get() = playback.muted
        set(value) { playback.muted = value }

    /** Starts communication mode and playback. Call when a session becomes active. */
    @Synchronized
    fun start(): Result<Unit> {
        if (_state.value.active) return Result.success(Unit)
        if (!router.activate()) return Result.failure(IllegalStateException("Audio focus denied (another call or app is using audio)"))
        return playback.start()
            .onSuccess { _state.value = _state.value.copy(active = true, outputLatencyMs = playback.outputLatencyMs, error = null) }
            .onFailure { router.deactivate() }
    }

    @Synchronized
    fun stop() {
        stopTransmit()
        playback.stop()
        router.deactivate()
        _state.value = AudioEngineState()
    }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Starts capturing; [onPacket] runs on the capture thread for every encoded packet. */
    @Synchronized
    fun startTransmit(
        profile: AudioProfile,
        noiseReduction: NoiseReduction,
        onPacket: (AudioPacket, captureTimeMs: Long) -> Unit,
    ): Result<Unit> {
        if (capture != null) return Result.success(Unit)
        if (!hasMicPermission()) return Result.failure(SecurityException("Microphone permission not granted"))
        val newCapture = AudioCapture(
            profile = profile,
            noiseReduction = noiseReduction,
            onPacket = onPacket,
            onLevel = { level -> _state.value = _state.value.copy(micLevel = level) },
            onError = ::reportError,
        )
        @Suppress("MissingPermission")
        return newCapture.start().onSuccess {
            capture = newCapture
            _state.value = _state.value.copy(transmitting = true, effects = newCapture.appliedEffects, error = null)
        }
    }

    @Synchronized
    fun stopTransmit() {
        capture?.stop()
        capture = null
        _state.value = _state.value.copy(transmitting = false, micLevel = 0f)
    }

    /** Feeds a received packet. [captureLocalMs] is the sender's capture time mapped to this phone's clock, if known. */
    fun onAudioReceived(sourceId: Long, packet: AudioPacket, arrivalMs: Long, captureLocalMs: Long?) {
        playback.submit(sourceId, packet, arrivalMs, captureLocalMs)
    }

    fun sourceStats(): List<SourceStats> = playback.stats()

    fun activeSources(): Set<Long> = playback.activeSources()

    private fun reportError(message: String) {
        _state.value = _state.value.copy(error = message)
    }
}
