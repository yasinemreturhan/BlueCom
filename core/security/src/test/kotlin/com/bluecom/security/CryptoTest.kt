package com.bluecom.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {

    @Test
    fun ecdhAgreesBothWays() {
        val a = Crypto.newKeyPair()
        val b = Crypto.newKeyPair()
        val bPublic = Crypto.decodePublic(Crypto.encodePublic(b.public))!!
        assertArrayEquals(Crypto.ecdh(a.private, bPublic), Crypto.ecdh(b.private, a.public))
    }

    @Test
    fun hkdfSeparatesByInfo() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val okm = Crypto.hkdf(ikm, salt, "bluecom", 42)
        assertEquals(42, okm.size)
        assertFalse(okm.contentEquals(Crypto.hkdf(ikm, salt, "other", 42)))
    }

    @Test
    fun hkdfMatchesRfc5869TestCase3() {
        // RFC 5869 A.3: no salt, no info.
        val okm = Crypto.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), "", 42)
        val expected = "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"
        assertEquals(expected, okm.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun aesGcmRoundTripAndTamperDetection() {
        val key = Crypto.randomBytes(32)
        val aad = byteArrayOf(1, 2, 3)
        val sealed = Crypto.seal(key, "hello".toByteArray(), aad)
        assertEquals(Crypto.sealedSize(5), sealed.size)
        assertArrayEquals("hello".toByteArray(), Crypto.open(key, sealed, aad))
        assertNull(Crypto.open(key, sealed, byteArrayOf(1, 2, 4)))
        assertNull(Crypto.open(key, sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, aad))
        assertNull(Crypto.open(Crypto.randomBytes(32), sealed, aad))
    }

    @Test
    fun signatures() {
        val keys = Crypto.newKeyPair()
        val sig = Crypto.sign(keys.private, byteArrayOf(1), byteArrayOf(2))
        assertTrue(Crypto.verify(keys.public, sig, byteArrayOf(1), byteArrayOf(2)))
        assertFalse(Crypto.verify(keys.public, sig, byteArrayOf(1), byteArrayOf(3)))
        assertFalse(Crypto.verify(Crypto.newKeyPair().public, sig, byteArrayOf(1), byteArrayOf(2)))
        val restored = Crypto.decodePrivate(Crypto.encodePrivate(keys.private))
        assertNotNull(restored)
        assertTrue(Crypto.verify(keys.public, Crypto.sign(restored!!, byteArrayOf(9)), byteArrayOf(9)))
    }

    @Test
    fun replayWindow() {
        val w = ReplayWindow(64)
        assertTrue(w.accept(10u))
        assertFalse(w.accept(10u))
        assertTrue(w.accept(12u))
        assertTrue(w.accept(11u))
        assertFalse(w.accept(11u))
        assertTrue(w.accept(100u))
        assertFalse("too old", w.accept(36u))
        assertTrue(w.accept(37u))
        assertTrue(w.accept(1000u))
        assertFalse(w.accept(100u))
    }

    @Test
    fun epochCipherKeepsPreviousKeyForGracePeriod() {
        var now = 0L
        val sender = EpochCipher({ now })
        val receiver = EpochCipher({ now }, graceMs = 1000)
        val k1 = Crypto.randomBytes(32)
        val k2 = Crypto.randomBytes(32)
        sender.install(1, k1)
        receiver.install(1, k1)
        val old = sender.seal(byteArrayOf(7), byteArrayOf())
        assertEquals(EpochCipher.sealedSize(1), old.size)
        receiver.install(2, k2)
        assertArrayEquals(byteArrayOf(7), receiver.open(old, byteArrayOf()))
        now = 2000
        assertNull(receiver.open(old, byteArrayOf()))
        sender.install(2, k2)
        assertArrayEquals(byteArrayOf(8), receiver.open(sender.seal(byteArrayOf(8), byteArrayOf()), byteArrayOf()))
    }
}
