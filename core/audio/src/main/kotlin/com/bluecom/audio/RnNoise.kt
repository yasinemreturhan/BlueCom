package com.bluecom.audio

import java.io.Closeable

/** How background noise is removed from the microphone before encoding. */
enum class NoiseReduction {
    /** No suppression at all (raw voice-communication path). */
    OFF,

    /** The phone's built-in NoiseSuppressor effect, if the device has one. Quality varies by vendor. */
    SYSTEM,

    /** RNNoise neural suppressor running in the app; same behaviour on every phone. */
    STRONG,
}

internal object RnNoiseNative {
    init {
        System.loadLibrary("bluecom_denoise")
    }

    @JvmStatic external fun create(): Long
    @JvmStatic external fun frameSize(): Int
    @JvmStatic external fun process(handle: Long, frame: FloatArray): Float
    @JvmStatic external fun destroy(handle: Long)
}

/**
 * RNNoise (Xiph) wrapper for 48 kHz mono 16-bit PCM. Processes 20 ms frames in place as two 10 ms
 * RNNoise frames and reports the higher voice-activity probability. Not thread-safe.
 */
class RnNoise : Closeable {
    private var handle = RnNoiseNative.create()
    private val frameSize = RnNoiseNative.frameSize()
    private val buffer = FloatArray(frameSize)

    init {
        if (handle == 0L) throw IllegalStateException("RNNoise init failed")
    }

    /** Denoises [pcm] in place; its length must be a multiple of the RNNoise frame size (480). Returns voice probability 0..1. */
    fun process(pcm: ShortArray): Float {
        check(handle != 0L) { "closed" }
        require(pcm.size % frameSize == 0) { "frame of ${pcm.size} samples is not a multiple of $frameSize" }
        var vad = 0f
        var offset = 0
        while (offset < pcm.size) {
            for (i in 0 until frameSize) buffer[i] = pcm[offset + i].toFloat()
            vad = maxOf(vad, RnNoiseNative.process(handle, buffer))
            for (i in 0 until frameSize) {
                pcm[offset + i] = buffer[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            offset += frameSize
        }
        return vad
    }

    override fun close() {
        RnNoiseNative.destroy(handle)
        handle = 0
    }
}
