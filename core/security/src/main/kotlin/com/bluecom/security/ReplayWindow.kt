package com.bluecom.security

/**
 * Sliding-window replay detector for one sender's sequence numbers (IPsec/DTLS style).
 * [accept] returns true the first time a sequence inside the window is seen.
 */
class ReplayWindow(private val size: Int = 64) {
    init {
        require(size in 1..64)
    }

    private var highest: Long = -1
    private var bitmap = 0L

    @Synchronized
    fun accept(sequence: UInt): Boolean {
        val seq = sequence.toLong()
        if (highest < 0 || seq > highest) {
            val shift = if (highest < 0) 64 else seq - highest
            bitmap = if (shift >= 64) 0L else bitmap shl shift.toInt()
            bitmap = bitmap or 1L
            highest = seq
            return true
        }
        val offset = highest - seq
        if (offset >= size) return false
        val mask = 1L shl offset.toInt()
        if (bitmap and mask != 0L) return false
        bitmap = bitmap or mask
        return true
    }

    @Synchronized
    fun reset() {
        highest = -1
        bitmap = 0
    }
}
