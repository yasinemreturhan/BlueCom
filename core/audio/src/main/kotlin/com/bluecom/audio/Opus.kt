package com.bluecom.audio

import com.bluecom.media.AudioPacket
import com.bluecom.media.AudioProfile
import java.io.Closeable

internal object OpusNative {
    init {
        System.loadLibrary("bluecom_opus")
    }

    @JvmStatic external fun encoderCreate(sampleRate: Int, maxBandwidth: Int, bitrate: Int, complexity: Int, fec: Boolean, lossPercent: Int): Long
    @JvmStatic external fun encoderSetBitrate(handle: Long, bitrate: Int): Int
    @JvmStatic external fun encode(handle: Long, pcm: ShortArray, frameSize: Int, out: ByteArray): Int
    @JvmStatic external fun encoderDestroy(handle: Long)
    @JvmStatic external fun decoderCreate(sampleRate: Int): Long
    @JvmStatic external fun decode(handle: Long, data: ByteArray?, pcm: ShortArray, frameSize: Int, fec: Boolean): Int
    @JvmStatic external fun decoderDestroy(handle: Long)
    @JvmStatic external fun version(): String
}

class OpusException(message: String) : Exception(message)

/**
 * Mono Opus encoder for one [AudioProfile]. Input is always [INPUT_RATE] PCM (so noise suppression can
 * run at 48 kHz); the profile caps the coded audio bandwidth, which keeps its bitrate. Not thread-safe.
 */
class OpusEncoder(val profile: AudioProfile, complexity: Int = 5, expectedLossPercent: Int = 10) : Closeable {
    private var handle = OpusNative.encoderCreate(INPUT_RATE, maxBandwidth(profile), profile.bitrate, complexity, true, expectedLossPercent)
    private val out = ByteArray(AudioPacket.MAX_FRAME_BYTES)

    init {
        if (handle == 0L) throw OpusException("encoder init failed for $profile")
    }

    fun encode(pcm: ShortArray): ByteArray {
        check(handle != 0L) { "encoder closed" }
        val length = OpusNative.encode(handle, pcm, SAMPLES_PER_FRAME, out)
        if (length < 0) throw OpusException("encode failed: $length")
        return out.copyOf(length)
    }

    override fun close() {
        OpusNative.encoderDestroy(handle)
        handle = 0
    }

    companion object {
        const val INPUT_RATE = 48_000
        const val SAMPLES_PER_FRAME = INPUT_RATE * AudioProfile.FRAME_MS / 1000
        private const val BANDWIDTH_WIDEBAND = 1103
        private const val BANDWIDTH_FULLBAND = 1105

        val libraryVersion: String get() = OpusNative.version()

        private fun maxBandwidth(profile: AudioProfile) =
            if (profile.sampleRate <= 16_000) BANDWIDTH_WIDEBAND else BANDWIDTH_FULLBAND
    }
}

/** Mono Opus decoder. Opus can decode any encoded bandwidth to the requested output rate. */
class OpusDecoder(val sampleRate: Int) : Closeable {
    private var handle = OpusNative.decoderCreate(sampleRate)
    val samplesPerFrame = sampleRate * AudioProfile.FRAME_MS / 1000

    init {
        if (handle == 0L) throw OpusException("decoder init failed at $sampleRate Hz")
    }

    /** Decodes [opus] into [pcm]; null runs packet loss concealment. Returns samples written. */
    fun decode(opus: ByteArray?, pcm: ShortArray, fromFec: Boolean = false): Int {
        check(handle != 0L) { "decoder closed" }
        val samples = OpusNative.decode(handle, opus, pcm, samplesPerFrame, fromFec)
        if (samples < 0) throw OpusException("decode failed: $samples")
        return samples
    }

    override fun close() {
        OpusNative.decoderDestroy(handle)
        handle = 0
    }
}
