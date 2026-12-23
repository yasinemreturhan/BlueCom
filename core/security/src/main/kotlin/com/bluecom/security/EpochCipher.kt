package com.bluecom.security

import java.nio.ByteBuffer

/**
 * Session-key encryption with key epochs. Sealed layout: epoch (u32) || nonce || ciphertext || tag.
 * The previous epoch stays usable for [graceMs] after a re-key so in-flight frames still decrypt.
 */
class EpochCipher(private val clockMs: () -> Long, private val graceMs: Long = 5_000) {
    private class EpochKey(val epoch: Int, val key: ByteArray)

    private var current: EpochKey? = null
    private var previous: EpochKey? = null
    private var previousUntil = 0L

    val epoch: Int? @Synchronized get() = current?.epoch

    @Synchronized
    fun install(epoch: Int, key: ByteArray) {
        require(key.size == Crypto.KEY_BYTES)
        val old = current
        if (old != null && old.epoch != epoch) {
            previous = old
            previousUntil = clockMs() + graceMs
        }
        current = EpochKey(epoch, key.copyOf())
    }

    @Synchronized
    fun clear() {
        current = null
        previous = null
    }

    fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val key = synchronized(this) { current } ?: error("no session key")
        return ByteBuffer.allocate(4).putInt(key.epoch).array() + Crypto.seal(key.key, plaintext, aad)
    }

    fun open(sealed: ByteArray, aad: ByteArray): ByteArray? {
        if (sealed.size < 4) return null
        val epoch = ByteBuffer.wrap(sealed, 0, 4).int
        val key = synchronized(this) {
            when {
                current?.epoch == epoch -> current
                previous?.epoch == epoch && clockMs() <= previousUntil -> previous
                else -> null
            }
        } ?: return null
        return Crypto.open(key.key, sealed.copyOfRange(4, sealed.size), aad)
    }

    companion object {
        fun sealedSize(plaintextSize: Int) = 4 + Crypto.sealedSize(plaintextSize)
    }
}
