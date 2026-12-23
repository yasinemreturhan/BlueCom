package com.bluecom.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** HELLO: sent by both sides right after a link is established. */
data class HelloPayload(
    val displayName: String,
    val capabilities: Int = 0,
) {
    fun encode(): ByteArray {
        val name = displayName.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME_BYTES) truncateUtf8(it) else it }
        return ByteBuffer.allocate(4 + 1 + name.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(capabilities)
            .put(name.size.toByte())
            .put(name)
            .array()
    }

    companion object {
        const val MAX_NAME_BYTES = 64

        fun decode(bytes: ByteArray): HelloPayload? {
            if (bytes.size < 5) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val capabilities = buffer.getInt()
            val nameLength = buffer.get().toInt() and 0xFF
            if (nameLength > MAX_NAME_BYTES || buffer.remaining() != nameLength) return null
            val name = ByteArray(nameLength).also(buffer::get)
            return HelloPayload(String(name, Charsets.UTF_8), capabilities)
        }

        private fun truncateUtf8(bytes: ByteArray): ByteArray {
            var end = MAX_NAME_BYTES
            // Step back over UTF-8 continuation bytes so we never split a code point.
            while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
            return bytes.copyOf(end)
        }
    }
}

/**
 * PONG echoes the PING's sequence and timestamp so the originator can compute RTT on its own clock,
 * and adds the responder's clock reading so the originator can estimate the clock offset.
 */
data class PongPayload(val pingSequence: UInt, val pingTimestampMs: UInt, val responderTimeMs: UInt? = null) {
    fun encode(): ByteArray {
        val buffer = ByteBuffer.allocate(if (responderTimeMs == null) 8 else 12).order(ByteOrder.BIG_ENDIAN)
            .putInt(pingSequence.toInt())
            .putInt(pingTimestampMs.toInt())
        responderTimeMs?.let { buffer.putInt(it.toInt()) }
        return buffer.array()
    }

    companion object {
        fun decode(bytes: ByteArray): PongPayload? {
            if (bytes.size != 8 && bytes.size != 12) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            return PongPayload(
                buffer.getInt().toUInt(),
                buffer.getInt().toUInt(),
                if (bytes.size == 12) buffer.getInt().toUInt() else null,
            )
        }
    }
}
