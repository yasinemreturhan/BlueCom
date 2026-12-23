package com.bluecom.session

import com.bluecom.media.AudioProfile
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.LocalIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end protocol tests: several phones in one JVM over [MemoryNetwork], each running the real
 * ConnectionManager + SessionManager stack with real cryptography.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {

    private class Phone(val id: String, val nodeId: Long, val connections: ConnectionManager, val session: SessionManager) {
        val audio = mutableListOf<IncomingAudio>()
        val events = mutableListOf<SessionEvent>()
        val phases = mutableListOf<SessionPhase>()
        val state get() = session.state.value
    }

    private val net = MemoryNetwork()

    private fun TestScope.phone(id: String, nodeId: Long, config: SessionConfig = SessionConfig()): Phone {
        val transport = net.node(id)
        val clock = { testScheduler.currentTime }
        val me = LocalIdentity(nodeId, id)
        val connections = ConnectionManager(transport, { me }, clock, backgroundScope, keepAliveMs = 2_000)
        val session = SessionManager(connections, { me }, clock, backgroundScope, config)
        return Phone(id, nodeId, connections, session).also { p ->
            backgroundScope.launch { session.audio.collect { p.audio += it } }
            backgroundScope.launch { session.events.collect { p.events += it } }
            backgroundScope.launch { session.state.collect { p.phases += it.phase } }
            runCurrent()
        }
    }

    private fun TestScope.settle(ms: Long = 3_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private suspend fun TestScope.host(p: Phone, mode: SessionMode = SessionMode.WALKIE_TALKIE, pin: String? = null): Long {
        val id = p.session.create(mode, "Group", pin, AudioProfile.BALANCED).getOrThrow()
        settle(100)
        return id
    }

    private suspend fun TestScope.join(p: Phone, sessionId: Long, credential: JoinCredential = JoinCredential.Open) {
        p.session.startBrowsing()
        settle(500)
        p.session.join(sessionId, credential).getOrThrow()
        settle(3_000)
    }

    private fun Phone.memberIds() = state.members.map { it.nodeId }.toSet()

    @Test
    fun walkieTalkieJoinFloorAndAudioThroughHost() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val b = phone("b", 3)
        val sid = host(host)
        join(a, sid)
        join(b, sid)

        assertEquals(SessionPhase.ACTIVE, a.state.phase)
        assertEquals(setOf(1L, 2L, 3L), host.memberIds())
        assertEquals(setOf(1L, 2L, 3L), b.memberIds())
        assertEquals(Role.SPEAKER, a.state.myRole)

        a.session.requestFloor()
        settle(500)
        assertEquals(2L, host.state.floor.holder)
        assertTrue(a.state.iHoldFloor)
        assertEquals(2L, b.state.floor.holder)

        a.session.sendAudio(byteArrayOf(1, 2, 3), testScheduler.currentTime)
        settle(200)
        assertEquals(1, host.audio.size)
        assertEquals(1, b.audio.size) // relayed by the host
        assertEquals(2L, b.audio.single().sourceId)
        assertTrue(b.audio.single().payload.contentEquals(byteArrayOf(1, 2, 3)))

        b.session.requestFloor()
        settle(500)
        assertTrue(b.events.any { it is SessionEvent.FloorDenied && it.reason == DenyReason.BUSY })

        a.session.releaseFloor()
        settle(500)
        b.session.requestFloor()
        settle(500)
        assertEquals(3L, a.state.floor.holder)

        // Audio from someone who does not hold the floor is ignored.
        val before = b.audio.size
        a.session.sendAudio(byteArrayOf(9), testScheduler.currentTime)
        settle(200)
        assertEquals(before, b.audio.size)
    }

    @Test
    fun hostPriorityOverridePreemptsSpeaker() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        a.session.requestFloor()
        settle(500)
        host.session.requestFloor(priority = true)
        settle(500)
        assertEquals(1L, a.state.floor.holder)
    }

    @Test
    fun talkTimeLimitFreesTheFloor() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        a.session.requestFloor()
        settle(500)
        settle(FloorController.DEFAULT_MAX_TALK_MS + 2_000L)
        assertEquals(null, a.state.floor.holder)
    }

    @Test
    fun pinAndQrAdmission() = runTest {
        val host = phone("host", 1)
        val wrong = phone("wrong", 2)
        val open = phone("open", 3)
        val right = phone("right", 4)
        val qr = phone("qr", 5)
        val sid = host(host, pin = "4821")

        join(wrong, sid, JoinCredential.Pin("0000"))
        assertEquals(SessionPhase.ENDED, wrong.state.phase)
        assertEquals(EndReason.JOIN_FAILED, wrong.state.endReason)

        join(open, sid, JoinCredential.Open)
        assertEquals(SessionPhase.ENDED, open.state.phase)

        join(right, sid, JoinCredential.Pin("4821"))
        assertEquals(SessionPhase.ACTIVE, right.state.phase)

        val invite = QrInvite.parse(host.session.invite()!!.encode())!!
        qr.session.joinWithInvite(invite)
        settle(3_000)
        assertEquals(SessionPhase.ACTIVE, qr.state.phase)
        assertEquals(setOf(1L, 4L, 5L), host.memberIds())
    }

    @Test
    fun lockedSessionRejectsNewcomers() = runTest {
        val host = phone("host", 1)
        val late = phone("late", 2)
        val sid = host(host)
        host.session.setLocked(true)
        settle(200)
        join(late, sid)
        assertEquals(EndReason.JOIN_FAILED, late.state.endReason)
        assertTrue(late.events.any { it is SessionEvent.JoinFailed && it.reason.contains("LOCKED") })
    }

    @Test
    fun removedMemberIsEjectedAndRekeyKeepsOthersWorking() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val b = phone("b", 3)
        val sid = host(host)
        join(a, sid)
        join(b, sid)

        host.session.remove(3)
        settle(1_000)
        assertEquals(EndReason.REMOVED, b.state.endReason)
        assertEquals(setOf(1L, 2L), a.memberIds())

        // After the re-key, audio still flows to remaining members.
        host.session.requestFloor()
        settle(500)
        host.session.sendAudio(byteArrayOf(7), testScheduler.currentTime)
        settle(200)
        assertEquals(1, a.audio.size)

        // The banned node cannot come back, even with the right credential.
        val again = phone("b2", 3)
        join(again, sid)
        assertEquals(EndReason.JOIN_FAILED, again.state.endReason)
    }

    @Test
    fun mutedMemberCannotTalk() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        host.session.setMuted(2, true)
        settle(500)
        a.session.requestFloor()
        settle(500)
        assertTrue(a.events.any { it is SessionEvent.FloorDenied && it.reason == DenyReason.MUTED })
    }

    @Test
    fun tourGuideListenersAskToSpeakAndHostPromotes() = runTest {
        val guide = phone("guide", 1)
        val listener = phone("listener", 2)
        val sid = host(guide, SessionMode.TOUR_GUIDE)
        join(listener, sid)
        assertEquals(Role.LISTENER, listener.state.myRole)

        guide.session.requestFloor()
        settle(500)
        assertEquals(1L, listener.state.floor.holder)
        assertEquals(0, listener.state.floor.maxTalkMs) // guide is not time-limited
        guide.session.sendAudio(byteArrayOf(5), testScheduler.currentTime)
        settle(200)
        assertEquals(1, listener.audio.size)
        guide.session.releaseFloor()
        settle(200)

        listener.session.requestFloor()
        settle(500)
        assertTrue(listener.events.any { it is SessionEvent.FloorDenied && it.reason == DenyReason.NOT_ALLOWED })

        listener.session.requestToSpeak()
        settle(500)
        assertEquals(listOf(2L), guide.state.speakRequests)
        guide.session.setRole(2, Role.SPEAKER)
        settle(500)
        assertEquals(Role.SPEAKER, listener.state.myRole)
        listener.session.requestFloor()
        settle(500)
        assertEquals(2L, guide.state.floor.holder)
    }

    @Test
    fun relayTreeCarriesAudioBeyondTheHostsCapacity() = runTest {
        val config = SessionConfig(maxChildren = 1)
        val host = phone("host", 1, config)
        val relay = phone("relay", 2, config)
        val leaf = phone("leaf", 3, config)
        val sid = host(host)
        join(relay, sid)
        assertEquals(1, relay.state.depth)

        join(leaf, sid)
        assertEquals(SessionPhase.ACTIVE, leaf.state.phase)
        assertEquals(2, leaf.state.depth)
        assertFalse("leaf must hang off the relay", "host" in net.nodes.getValue("leaf").links)

        host.session.requestFloor()
        settle(500)
        host.session.sendAudio(byteArrayOf(1), testScheduler.currentTime)
        settle(200)
        assertEquals(1, leaf.audio.size)
        assertEquals(null, leaf.audio.single().captureLocalMs) // relayed: sender clock offset unknown

        host.session.releaseFloor()
        settle(200)
        leaf.session.requestFloor()
        settle(500)
        assertEquals(3L, host.state.floor.holder)
        leaf.session.sendAudio(byteArrayOf(2), testScheduler.currentTime)
        settle(200)
        assertEquals(1, host.audio.size)
        assertEquals(2, relay.audio.size) // the relay also listens: host audio + leaf audio
    }

    @Test
    fun memberReconnectsAfterLinkLoss() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)

        net.drop("host", "a")
        settle(2_000)
        assertTrue("went through RECONNECTING", SessionPhase.RECONNECTING in a.phases)
        settle(6_000)
        assertEquals(SessionPhase.ACTIVE, a.state.phase)

        host.session.requestFloor()
        settle(500)
        host.session.sendAudio(byteArrayOf(3), testScheduler.currentTime)
        settle(200)
        assertEquals(1, a.audio.size)
    }

    @Test
    fun memberGivesUpWhenHostIsGone() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        net.outOfRange += setOf("host", "a")
        host.session.close() // host vanishes from the air
        net.drop("host", "a")
        settle(SessionConfig().reconnectTimeoutMs + 5_000)
        assertEquals(SessionPhase.ENDED, a.state.phase)
    }

    @Test
    fun hostCloseEndsSessionForEveryone() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        host.session.close()
        settle(1_000)
        assertEquals(EndReason.CLOSED_BY_HOST, a.state.endReason)
    }

    @Test
    fun hostTransferHandsOverAuthority() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val b = phone("b", 3)
        val sid = host(host)
        join(a, sid)
        join(b, sid)

        host.session.transferHost(2)
        settle(1_500)
        assertEquals(Role.HOST, a.state.myRole)
        assertTrue(a.events.any { it == SessionEvent.BecameHost })
        assertEquals(2L, b.state.hostNodeId)
        assertEquals(Role.SPEAKER, host.state.myRole)

        // The new host now arbitrates the floor and signs grants that others accept.
        b.session.requestFloor()
        settle(500)
        assertEquals(3L, host.state.floor.holder)
        assertEquals(3L, b.state.floor.holder)

        // ...and can moderate.
        a.session.remove(1)
        settle(1_000)
        assertEquals(EndReason.REMOVED, host.state.endReason)
    }

    @Test
    fun voluntaryLeaveUpdatesRoster() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        a.session.leave()
        settle(500)
        assertEquals(setOf(1L), host.memberIds())
        assertEquals(EndReason.LEFT, a.state.endReason)
    }

    @Test
    fun adaptiveProfileStepsDownOnReportedLoss() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        a.session.receiverLoss = { 0.2 }
        settle(25_000)
        assertEquals(AudioProfile.LOW_BANDWIDTH, a.state.settings!!.profile)
        a.session.receiverLoss = { 0.0 }
        settle(25_000)
        assertEquals(AudioProfile.BALANCED, a.state.settings!!.profile)
    }

    @Test
    fun relayAdvertisesOnlyWhileActive() = runTest {
        val host = phone("host", 1)
        val a = phone("a", 2)
        val sid = host(host)
        join(a, sid)
        val advert = SessionAdvert.parse(net.nodes.getValue("a").advertisedName!!)
        assertNotNull(advert)
        assertEquals(1, advert!!.depth)
        assertEquals(sid, advert.sessionId)
    }
}
