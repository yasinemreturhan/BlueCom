package com.bluecom.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

sealed interface DecodeResult {
    data class Ok(val frame: Frame) : DecodeResult
    data class Error(val reason: String) : DecodeResult
}

/**
 * Big-endian, fixed 32-byte header followed by the payload.
 *
 * ```
 * off size field
 *  0   1   magic (0xBC)
 *  1   1   version
 *  2   1   type
 *  3   1   flags
 *  4   1   hopLimit   (mutable, not authenticated)
 *  5   1   hopCount   (mutable, not authenticated)
 *  6   2   payloadLength
 *  8   8   sessionId
 * 16   8   sourceId
 * 24   4   sequence
 * 28   4   timestampMs (sender monotonic clock, truncated to 32 bits)
 * 32   n   payload (up to Frame.MAX_PAYLOAD_BYTES)
 * ```
 */
object FrameCodec {
    const val MAGIC = 0xBC
    const val VERSION = 1
    const val HEADER_SIZE = 32
    const val HOP_LIMIT_OFFSET = 4
    const val HOP_COUNT_OFFSET = 5

    fun encode(frame: Frame): ByteArray {
        val buffer = ByteBuffer.allocate(HEADER_SIZE + frame.payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC.toByte())
        buffer.put(VERSION.toByte())
        buffer.put(frame.type.wire.toByte())
        buffer.put(frame.flags.toByte())
        buffer.put(frame.hopLimit.toByte())
        buffer.put(frame.hopCount.toByte())
        buffer.putShort(frame.payload.size.toShort())
        buffer.putLong(frame.sessionId)
        buffer.putLong(frame.sourceId)
        buffer.putInt(frame.sequence.toInt())
        buffer.putInt(frame.timestampMs.toInt())
        buffer.put(frame.payload)
        return buffer.array()
    }

    fun decode(bytes: ByteArray): DecodeResult {
        if (bytes.size < HEADER_SIZE) return DecodeResult.Error("short frame: ${bytes.size} bytes")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = buffer.get().toInt() and 0xFF
        if (magic != MAGIC) return DecodeResult.Error("bad magic: $magic")
        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION) return DecodeResult.Error("unsupported version: $version")
        val typeWire = buffer.get().toInt() and 0xFF
        val type = FrameType.fromWire(typeWire) ?: return DecodeResult.Error("unknown type: $typeWire")
        val flags = buffer.get().toInt() and 0xFF
        val hopLimit = buffer.get().toInt() and 0xFF
        val hopCount = buffer.get().toInt() and 0xFF
        val payloadLength = buffer.getShort().toInt() and 0xFFFF
        if (payloadLength > Frame.MAX_PAYLOAD_BYTES) return DecodeResult.Error("payload too large: $payloadLength")
        if (bytes.size != HEADER_SIZE + payloadLength) {
            return DecodeResult.Error("length mismatch: header says $payloadLength, got ${bytes.size - HEADER_SIZE}")
        }
        val sessionId = buffer.getLong()
        val sourceId = buffer.getLong()
        val sequence = buffer.getInt().toUInt()
        val timestampMs = buffer.getInt().toUInt()
        val payload = ByteArray(payloadLength)
        buffer.get(payload)
        return DecodeResult.Ok(
            Frame(type, flags, hopLimit, hopCount, sessionId, sourceId, sequence, timestampMs, payload),
        )
    }

    /** Associated data for a frame whose final payload will be [payloadLength] bytes long. */
    fun associatedData(frame: Frame, payloadLength: Int): ByteArray {
        val header = encode(frame.copy(payload = Frame.EMPTY))
        header[6] = (payloadLength shr 8).toByte()
        header[7] = payloadLength.toByte()
        return associatedData(header)
    }

    /** Header bytes with the relay-mutable fields zeroed; used as AEAD associated data. */
    fun associatedData(encoded: ByteArray): ByteArray {
        require(encoded.size >= HEADER_SIZE)
        val aad = encoded.copyOfRange(0, HEADER_SIZE)
        aad[HOP_LIMIT_OFFSET] = 0
        aad[HOP_COUNT_OFFSET] = 0
        return aad
    }
}
