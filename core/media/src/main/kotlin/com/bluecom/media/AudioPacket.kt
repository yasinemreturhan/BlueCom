package com.bluecom.media

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Plaintext body of an AUDIO frame (encrypted as a whole by the session layer).
 *
 * ```
 * u8  version
 * u8  profileId
 * u8  flags            bit0 = first packet of a talk spurt
 * u8  frameCount       1..MAX_FRAMES
 * u32 firstFrameIndex  per-sender 20 ms frame counter
 * repeat frameCount: u16 length, opus bytes
 * ```
 */
class AudioPacket(
    val profile: AudioProfile,
    val firstFrameIndex: UInt,
    val frames: List<ByteArray>,
    val startOfSpurt: Boolean = false,
) {
    init {
        require(frames.size in 1..MAX_FRAMES) { "frame count ${frames.size}" }
        require(frames.all { it.size <= MAX_FRAME_BYTES }) { "opus frame too large" }
    }

    fun encode(): ByteArray {
        val size = HEADER + frames.sumOf { 2 + it.size }
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
            .put(VERSION.toByte())
            .put(profile.id.toByte())
            .put((if (startOfSpurt) FLAG_SPURT_START else 0).toByte())
            .put(frames.size.toByte())
            .putInt(firstFrameIndex.toInt())
        frames.forEach { buffer.putShort(it.size.toShort()).put(it) }
        return buffer.array()
    }

    companion object {
        const val VERSION = 1
        const val MAX_FRAMES = 4
        const val MAX_FRAME_BYTES = 1275
        private const val HEADER = 8
        private const val FLAG_SPURT_START = 0x01

        fun decode(bytes: ByteArray): AudioPacket? {
            if (bytes.size < HEADER) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            if (buffer.get().toInt() != VERSION) return null
            val profile = AudioProfile.fromId(buffer.get().toInt() and 0xFF) ?: return null
            val flags = buffer.get().toInt() and 0xFF
            val count = buffer.get().toInt() and 0xFF
            if (count !in 1..MAX_FRAMES) return null
            val first = buffer.getInt().toUInt()
            val frames = ArrayList<ByteArray>(count)
            repeat(count) {
                if (buffer.remaining() < 2) return null
                val length = buffer.getShort().toInt() and 0xFFFF
                if (length > MAX_FRAME_BYTES || buffer.remaining() < length) return null
                frames += ByteArray(length).also(buffer::get)
            }
            if (buffer.hasRemaining()) return null
            return AudioPacket(profile, first, frames, flags and FLAG_SPURT_START != 0)
        }
    }
}
