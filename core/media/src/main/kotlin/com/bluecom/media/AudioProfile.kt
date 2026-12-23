package com.bluecom.media

/** Wire ids are stable; receivers decode with the profile named in each packet. */
enum class AudioProfile(
    val id: Int,
    val sampleRate: Int,
    val bitrate: Int,
    val framesPerPacket: Int,
) {
    LOW_BANDWIDTH(id = 1, sampleRate = 16_000, bitrate = 12_000, framesPerPacket = 2),
    BALANCED(id = 2, sampleRate = 16_000, bitrate = 24_000, framesPerPacket = 1),
    HIGH_QUALITY(id = 3, sampleRate = 48_000, bitrate = 48_000, framesPerPacket = 1);

    val samplesPerFrame: Int get() = sampleRate * FRAME_MS / 1000

    fun lower(): AudioProfile = entries.getOrNull(ordinal - 1) ?: this
    fun higher(): AudioProfile = entries.getOrNull(ordinal + 1) ?: this

    companion object {
        const val FRAME_MS = 20
        fun fromId(id: Int): AudioProfile? = entries.firstOrNull { it.id == id }
    }
}
