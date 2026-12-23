package com.bluecom.protocol

/**
 * One protocol frame. See docs/ARCHITECTURE.md "Packet protocol" for the byte layout.
 *
 * [sessionId], [sourceId], [sequence], [timestampMs], [type] and [flags] are immutable end to end
 * and are covered by the AEAD associated data once encryption is enabled. [hopLimit] and
 * [hopCount] are rewritten by relays and are therefore excluded from authentication.
 */
data class Frame(
    val type: FrameType,
    val flags: Int = 0,
    val hopLimit: Int = DEFAULT_HOP_LIMIT,
    val hopCount: Int = 0,
    val sessionId: Long,
    val sourceId: Long,
    val sequence: UInt,
    val timestampMs: UInt,
    val payload: ByteArray = EMPTY,
) {
    init {
        require(flags in 0..0xFF) { "flags out of range" }
        require(hopLimit in 0..0xFF) { "hopLimit out of range" }
        require(hopCount in 0..0xFF) { "hopCount out of range" }
        require(payload.size <= MAX_PAYLOAD_BYTES) { "payload too large: ${payload.size}" }
    }

    fun hasFlag(flag: Int): Boolean = flags and flag != 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Frame) return false
        return type == other.type && flags == other.flags && hopLimit == other.hopLimit &&
            hopCount == other.hopCount && sessionId == other.sessionId && sourceId == other.sourceId &&
            sequence == other.sequence && timestampMs == other.timestampMs &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + flags
        result = 31 * result + hopLimit
        result = 31 * result + hopCount
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + sourceId.hashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        const val FLAG_ENCRYPTED = 0x01
        const val FLAG_PRIORITY = 0x04

        const val DEFAULT_HOP_LIMIT = 4
        const val MAX_PAYLOAD_BYTES = 16 * 1024
        val EMPTY = ByteArray(0)
    }
}
