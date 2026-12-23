package com.bluecom.session

import com.bluecom.media.AudioProfile
import com.bluecom.transport.TransportKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecsTest {

    @Test
    fun advertRoundTripAndSanitising() {
        val advert = SessionAdvert(SessionMode.TOUR_GUIDE, -42L, 2, 3, 4, pinProtected = true, locked = false, "Müze|Turu", "Rehber Ayşe Hanım Uzun")
        val parsed = SessionAdvert.parse(advert.encode())!!
        assertEquals(-42L, parsed.sessionId)
        assertEquals(SessionMode.TOUR_GUIDE, parsed.mode)
        assertEquals("Müze/Turu", parsed.sessionName)
        assertEquals(SessionAdvert.MAX_NAME_CHARS, parsed.hostName.length)
        assertTrue(parsed.pinProtected)
        assertNull(SessionAdvert.parse("Ayşe's phone"))
        assertNull(SessionAdvert.parse("BC1|X|1|0|1|1|-|a|b"))
    }

    @Test
    fun advertScorePrefersShallowAndCharged() {
        val host = SessionAdvert(SessionMode.WALKIE_TALKIE, 1, 0, 1, 1, false, false, "", "")
        val relay = host.copy(depth = 1, batteryBucket = 4)
        assertTrue(host.score() < relay.score())
    }

    @Test
    fun qrInviteRoundTrip() {
        val invite = QrInvite(0x1234L, SessionMode.TOUR_GUIDE, ByteArray(16) { it.toByte() }, "Topkapı & Saray", TransportKind.WIFI_DIRECT)
        val parsed = QrInvite.parse(invite.encode())!!
        assertEquals(0x1234L, parsed.sessionId)
        assertEquals("Topkapı & Saray", parsed.sessionName)
        assertArrayEquals(invite.secret, parsed.secret)
        assertEquals(TransportKind.WIFI_DIRECT, parsed.transport)
        assertNull(QrInvite.parse("https://example.com"))
        assertNull(QrInvite.parse("bluecom://join?v=1&s=12&m=W&k=AAAA"))
    }

    @Test
    fun messagesRoundTrip() {
        val roster = Control.Roster(
            7,
            SessionSettings(SessionMode.WALKIE_TALKIE, "Ekip", AudioProfile.HIGH_QUALITY, locked = true, pinProtected = false),
            listOf(Member(1, "a", Role.HOST), Member(2, "b", Role.LISTENER, muted = true, depth = 2)),
        )
        val decoded = Control.decode(roster.encode()) as Control.Roster
        assertEquals(7, decoded.version)
        assertEquals(roster.settings, decoded.settings)
        assertEquals(roster.members, decoded.members)

        val request = KeyExchange.JoinRequest(0, ByteArray(91), ByteArray(16), 2, "Ali")
        val r = KeyExchange.decode(request.encode()) as KeyExchange.JoinRequest
        assertEquals("Ali", r.name)
        assertEquals(2, r.credential)

        val grant = Floor.decodeGrant(Floor.Grant(5, 9, 60_000).encode())!!
        assertEquals(5L, grant.holder)
        assertNull(Control.decode(byteArrayOf(99)))
        assertNull(KeyExchange.decode(request.encode() + 0))
    }

    @Test
    fun handoverRoundTrip() {
        val body = HandoverBody(3, ByteArray(32), ByteArray(10), ByteArray(91), ByteArray(16), "1234",
            mapOf(5L to ByteArray(32)), mapOf(5L to ByteArray(16)), setOf(9L), 12, AudioProfile.BALANCED.id)
        val decoded = HandoverBody.decode(body.encode())!!
        assertEquals("1234", decoded.pin)
        assertEquals(setOf(9L), decoded.banned)
        assertEquals(12, decoded.rosterVersion)
    }

    @Test
    fun floorControllerRules() {
        val floor = FloorController(SessionMode.WALKIE_TALKIE)
        val host = Member(1, "h", Role.HOST)
        val speaker = Member(2, "s", Role.SPEAKER)
        val other = Member(3, "o", Role.SPEAKER)
        assertTrue(floor.request(speaker, false, null, 0) is FloorController.Decision.Granted)
        assertEquals(FloorController.Decision.Denied(DenyReason.BUSY), floor.request(other, true, Role.SPEAKER, 0))
        assertTrue(floor.request(host, true, Role.SPEAKER, 0) is FloorController.Decision.Granted)
        assertTrue(!floor.release(2))
        assertTrue(floor.release(1))
        assertEquals(FloorController.Decision.Denied(DenyReason.MUTED), floor.request(speaker.copy(muted = true), false, null, 0))
        assertEquals(FloorController.Decision.Denied(DenyReason.NOT_ALLOWED), floor.request(speaker.copy(role = Role.LISTENER), false, null, 0))
    }

    @Test
    fun duplicateFilterExpires() {
        val filter = DuplicateFilter(ttlMs = 100)
        assertTrue(filter.firstSeen(1, 1u, 0))
        assertTrue(!filter.firstSeen(1, 1u, 50))
        assertTrue(filter.firstSeen(1, 2u, 50))
        assertTrue(filter.firstSeen(1, 1u, 200))
    }
}
