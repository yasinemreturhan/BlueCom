package com.bluecom.protocol

/**
 * Wire values are stable: never renumber an existing entry.
 * Ranges: 0x01-0x0F link control, 0x10-0x1F media, 0x20-0x2F floor control,
 * 0x30-0x3F session control, 0x40-0x4F security.
 */
enum class FrameType(val wire: Int) {
    HELLO(0x01),
    PING(0x02),
    PONG(0x03),
    BYE(0x04),

    AUDIO(0x10),

    FLOOR_REQUEST(0x20),
    FLOOR_GRANT(0x21),
    FLOOR_RELEASE(0x22),
    FLOOR_DENY(0x23),

    SESSION_CONTROL(0x30),

    KEY_EXCHANGE(0x40);

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun fromWire(value: Int): FrameType? = byWire[value]
    }
}
