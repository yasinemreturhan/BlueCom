package com.bluecom.audio

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresPermission
import com.bluecom.media.AudioPacket
import com.bluecom.media.AudioProfile
import kotlin.math.abs

/** Which platform voice-processing effects were actually enabled for the current capture. */
data class CaptureEffects(
    val echoCanceler: Boolean,
    val noiseSuppressor: Boolean,
    val gainControl: Boolean,
    /** RNNoise running in the app (see [NoiseReduction.STRONG]). */
    val neuralNoiseSuppressor: Boolean = false,
)

/**
 * Microphone → Opus → [AudioPacket] on a dedicated audio-priority thread.
 * [onPacket] is called on that thread with the packet and the monotonic capture time of its first frame.
 */
internal class AudioCapture(
    private val profile: AudioProfile,
    private val noiseReduction: NoiseReduction,
    private val onPacket: (AudioPacket, captureTimeMs: Long) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onError: (String) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var effects = emptyList<AudioEffect>()
    var appliedEffects = CaptureEffects(false, false, false)
        private set

    /** Frame counter continues across talk spurts so receivers see a monotonic index. */
    private var frameIndex: UInt = (System.nanoTime() and 0xFFFF).toUInt()

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start(): Result<Unit> {
        if (running) return Result.success(Unit)
        val frameBytes = OpusEncoder.SAMPLES_PER_FRAME * 2
        val minBuffer = AudioRecord.getMinBufferSize(OpusEncoder.INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return Result.failure(IllegalStateException("Microphone does not support ${OpusEncoder.INPUT_RATE} Hz"))
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                OpusEncoder.INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, frameBytes * 4),
            )
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return Result.failure(IllegalStateException("Microphone unavailable"))
        }
        val denoiser = if (noiseReduction == NoiseReduction.STRONG) runCatching { RnNoise() }.getOrNull() else null
        // Two suppressors in a row add artefacts, so the phone's own one is used only without RNNoise
        // (or as the fallback when RNNoise could not start).
        attachEffects(record.audioSessionId, systemNoiseSuppressor = noiseReduction != NoiseReduction.OFF && denoiser == null)
        appliedEffects = appliedEffects.copy(neuralNoiseSuppressor = denoiser != null)
        val encoder = try {
            OpusEncoder(profile)
        } catch (e: OpusException) {
            releaseEffects()
            denoiser?.close()
            record.release()
            return Result.failure(e)
        }
        running = true
        thread = Thread({ loop(record, encoder, denoiser) }, "bluecom-capture").also { it.start() }
        return Result.success(Unit)
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop(record: AudioRecord, encoder: OpusEncoder, denoiser: RnNoise?) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val pcm = ShortArray(OpusEncoder.SAMPLES_PER_FRAME)
        val pending = ArrayList<ByteArray>(profile.framesPerPacket)
        var packetStart = 0L
        var firstPacket = true
        try {
            record.startRecording()
            while (running) {
                var filled = 0
                while (filled < pcm.size && running) {
                    val read = record.read(pcm, filled, pcm.size - filled)
                    if (read < 0) {
                        onError("Microphone read failed ($read)")
                        running = false
                        break
                    }
                    filled += read
                }
                if (!running) break
                // The frame just read started one frame duration ago.
                if (pending.isEmpty()) packetStart = SystemClock.elapsedRealtime() - AudioProfile.FRAME_MS
                denoiser?.process(pcm)
                onLevel(peakLevel(pcm))
                pending += encoder.encode(pcm)
                if (pending.size == profile.framesPerPacket) {
                    val packet = AudioPacket(profile, frameIndex, pending.toList(), startOfSpurt = firstPacket)
                    frameIndex += pending.size.toUInt()
                    firstPacket = false
                    pending.clear()
                    onPacket(packet, packetStart)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "capture failed", e)
            onError(e.message ?: "capture failed")
        } finally {
            runCatching { record.stop() }
            releaseEffects()
            record.release()
            encoder.close()
            denoiser?.close()
            onLevel(0f)
            running = false
        }
    }

    private fun attachEffects(sessionId: Int, systemNoiseSuppressor: Boolean) {
        val created = mutableListOf<AudioEffect>()
        fun <T : AudioEffect> tryCreate(available: Boolean, create: () -> T?): Boolean {
            if (!available) return false
            val effect = runCatching { create() }.getOrNull() ?: return false
            return runCatching { effect.enabled = true; created += effect; true }.getOrDefault(false)
        }
        val aec = tryCreate(AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler.create(sessionId) }
        val ns = systemNoiseSuppressor && tryCreate(NoiseSuppressor.isAvailable()) { NoiseSuppressor.create(sessionId) }
        val agc = tryCreate(AutomaticGainControl.isAvailable()) { AutomaticGainControl.create(sessionId) }
        effects = created
        appliedEffects = CaptureEffects(aec, ns, agc)
    }

    private fun releaseEffects() {
        effects.forEach { runCatching { it.release() } }
        effects = emptyList()
    }

    private fun peakLevel(pcm: ShortArray): Float {
        var peak = 0
        for (s in pcm) peak = maxOf(peak, abs(s.toInt()))
        return peak / Short.MAX_VALUE.toFloat()
    }

    private companion object {
        const val TAG = "AudioCapture"
    }
}
