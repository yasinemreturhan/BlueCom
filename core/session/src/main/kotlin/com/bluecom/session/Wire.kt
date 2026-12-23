package com.bluecom.session

import java.io.ByteArrayOutputStream

class WireException(message: String) : Exception(message)

/** Minimal big-endian binary writer for session messages. */
class WireWriter {
    private val out = ByteArrayOutputStream()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }
    fun u16(v: Int) = apply { u8(v shr 8); u8(v) }
    fun u32(v: Int) = apply { u16(v shr 16); u16(v) }
    fun u64(v: Long) = apply { u32((v shr 32).toInt()); u32(v.toInt()) }
    fun raw(bytes: ByteArray) = apply { out.write(bytes) }

    /** u16 length prefix. */
    fun bytes(bytes: ByteArray) = apply {
        require(bytes.size <= 0xFFFF)
        u16(bytes.size)
        raw(bytes)
    }

    /** u8 length prefix, UTF-8, truncated on a code point boundary to [maxBytes]. */
    fun str(value: String, maxBytes: Int = 64) = apply {
        var encoded = value.toByteArray(Charsets.UTF_8)
        if (encoded.size > maxBytes) {
            var end = maxBytes
            while (end > 0 && (encoded[end].toInt() and 0xC0) == 0x80) end--
            encoded = encoded.copyOf(end)
        }
        u8(encoded.size)
        raw(encoded)
    }

    fun bool(v: Boolean) = u8(if (v) 1 else 0)

    fun toByteArray(): ByteArray = out.toByteArray()
}

class WireReader(private val bytes: ByteArray) {
    private var pos = 0

    val remaining: Int get() = bytes.size - pos

    private fun need(n: Int) {
        if (remaining < n) throw WireException("truncated: need $n, have $remaining")
    }

    fun u8(): Int {
        need(1)
        return bytes[pos++].toInt() and 0xFF
    }

    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Int = (u16() shl 16) or u16()
    fun u64(): Long = (u32().toLong() shl 32) or (u32().toLong() and 0xFFFF_FFFFL)

    fun raw(n: Int): ByteArray {
        need(n)
        return bytes.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun bytes(): ByteArray = raw(u16())
    fun str(): String = String(raw(u8()), Charsets.UTF_8)
    fun bool(): Boolean = u8() != 0

    fun end() {
        if (remaining != 0) throw WireException("$remaining trailing bytes")
    }
}

inline fun <T> decodeOrNull(bytes: ByteArray, block: WireReader.() -> T): T? = try {
    WireReader(bytes).block()
} catch (_: WireException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
