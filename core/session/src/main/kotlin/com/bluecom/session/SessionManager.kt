package com.bluecom.session

import com.bluecom.media.AudioProfile
import com.bluecom.protocol.Frame
import com.bluecom.protocol.FrameCodec
import com.bluecom.protocol.FrameType
import com.bluecom.security.Crypto
import com.bluecom.security.EpochCipher
import com.bluecom.security.ReplayWindow
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.LocalIdentity
import com.bluecom.transport.PeerId
import com.bluecom.transport.PendingConnection
import com.bluecom.transport.ReceivedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap

data class SessionConfig(
    val maxChildren: Int = 4,
    val maxDepth: Int = 3,
    val maxMembers: Int = 100,
    val hopLimit: Int = 8,
    val joinTimeoutMs: Long = 20_000,
    val reconnectTimeoutMs: Long = 60_000,
    val memberTimeoutMs: Long = 30_000,
    val hostTimeoutMs: Long = 30_000,
    val reportIntervalMs: Long = 5_000,
    val rosterIntervalMs: Long = 10_000,
    val tickMs: Long = 1_000,
    val strangerLinkTimeoutMs: Long = 45_000,
)

/**
 * Walkie-Talkie and Tour Guide sessions on top of [ConnectionManager]:
 * authenticated joining, session-key encryption, host-arbitrated floor control, roles and
 * moderation, re-keying, host transfer, multi-hop forwarding along a relay tree, battery-aware
 * relay advertising and reconnection. Audio itself is opaque bytes here.
 */
class SessionManager(
    private val connections: ConnectionManager,
    private val identity: suspend () -> LocalIdentity,
    private val clockMs: () -> Long,
    private val scope: CoroutineScope,
    private val config: SessionConfig = SessionConfig(),
    private val battery: () -> BatteryInfo? = { null },
) {
    private class PendingJoin(val joinerId: Long, val name: String, val transcript: ByteArray, val shared: ByteArray, val atMs: Long)

    private class Report(val report: Control.Report, val atMs: Long)

    private class HostData(
        var signing: KeyPair,
        val joinSecret: ByteArray,
        val pin: String?,
        val memberKeys: MutableMap<Long, ByteArray>,
        val rejoinTokens: MutableMap<Long, ByteArray>,
        val banned: MutableSet<Long>,
        val floor: FloorController,
        var epoch: Int,
        var sessionKey: ByteArray,
        val maxProfile: AudioProfile,
    ) {
        val pending = HashMap<Long, PendingJoin>()
        val lastHeard = ConcurrentHashMap<Long, Long>()
        val highestSeq = ConcurrentHashMap<Long, UInt>()
        val reports = HashMap<Long, Report>()
        val speakRequests = LinkedHashSet<Long>()
        var lastRosterMs = 0L
        var lastProfileChangeMs = 0L
    }

    private class Active(
        val id: Long,
        @Volatile var settings: SessionSettings,
        @Volatile var hostNodeId: Long,
        @Volatile var hostKey: PublicKey,
        val cipher: EpochCipher,
        @Volatile var members: List<Member>,
        @Volatile var rosterVersion: Int,
        @Volatile var myRole: Role,
        var memberKey: ByteArray?,
        var rejoinToken: ByteArray?,
        @Volatile var depth: Int,
        @Volatile var parent: PeerId?,
        @Volatile var host: HostData?,
        @Volatile var hostLastHeardMs: Long,
    ) {
        @Volatile var floor = FloorState()
        @Volatile var previousHolder: Long? = null
        @Volatile var previousHolderUntil = 0L
        var lastReportMs = 0L
        var reconnectStartedMs = 0L
        var pendingHandover: HandoverBody? = null
    }

    private class Joining(
        val sessionId: Long,
        val credential: JoinCredential,
        val ephemeral: KeyPair,
        val nonce: ByteArray,
        val peer: PeerId,
        val depth: Int,
        val startedMs: Long,
    ) {
        var transcript: ByteArray? = null
        var memberKey: ByteArray? = null
    }

    private val lock = Mutex()
    private val dedup = DuplicateFilter()
    private val replay = ConcurrentHashMap<Long, ReplayWindow>()

    @Volatile private var active: Active? = null
    @Volatile private var joining: Joining? = null
    @Volatile private var phase = SessionPhase.IDLE
    @Volatile private var myNodeId = 0L
    private var myName = ""
    private var endReason: EndReason? = null
    private var lastError: String? = null
    private var tickJob: Job? = null
    private var currentAdvert: String? = null
    private val linkFirstSeen = HashMap<PeerId, Long>()

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val _audio = MutableSharedFlow<IncomingAudio>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val audio: SharedFlow<IncomingAudio> = _audio.asSharedFlow()

    private val outgoingAudio = Channel<Pair<ByteArray, Long>>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Loss ratio of received audio (0..1), reported to the host for adaptive bitrate. */
    @Volatile var receiverLoss: () -> Double = { 0.0 }

    /** Whether this phone may forward audio to others. */
    @Volatile var relayEnabled: Boolean = true

    val nearbySessions: StateFlow<List<DiscoveredSession>> = connections.state
        .map { s -> s.discovered.mapNotNull { d -> SessionAdvert.parse(d.name)?.let { DiscoveredSession(d.peer, it) } } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch { connections.frames.collect { runCatching { onFrame(it) } } }
        scope.launch {
            for ((payload, captureMs) in outgoingAudio) {
                val a = active ?: continue
                if (a.floor.holder != myNodeId) continue
                runCatching { sendSealed(a, FrameType.AUDIO, payload, signed = false, timestampMs = captureMs) }
            }
        }
    }

    // ---------------------------------------------------------------- public API

    suspend fun startBrowsing(): Result<Unit> = connections.startDiscovery()

    suspend fun stopBrowsing() {
        if (phase == SessionPhase.IDLE || phase == SessionPhase.ENDED) connections.stopDiscovery()
    }

    suspend fun create(mode: SessionMode, name: String, pin: String?, profile: AudioProfile): Result<Long> = lock.withLock {
        if (inSession()) return Result.failure(IllegalStateException("Already in a session"))
        val me = identity()
        myNodeId = me.nodeId
        myName = me.displayName
        val sessionId = nonZeroRandom()
        val signing = Crypto.newKeyPair()
        val sessionKey = Crypto.randomBytes(32)
        val cipher = EpochCipher(clockMs).apply { install(1, sessionKey) }
        val host = HostData(
            signing = signing,
            joinSecret = Crypto.randomBytes(16),
            pin = pin?.takeIf { it.isNotBlank() },
            memberKeys = HashMap(),
            rejoinTokens = HashMap(),
            banned = HashSet(),
            floor = FloorController(mode),
            epoch = 1,
            sessionKey = sessionKey,
            maxProfile = profile,
        )
        val settings = SessionSettings(mode, name.ifBlank { me.displayName }, profile, pinProtected = host.pin != null)
        active = Active(
            id = sessionId,
            settings = settings,
            hostNodeId = me.nodeId,
            hostKey = signing.public,
            cipher = cipher,
            members = listOf(Member(me.nodeId, me.displayName, Role.HOST)),
            rosterVersion = 1,
            myRole = Role.HOST,
            memberKey = null,
            rejoinToken = null,
            depth = 0,
            parent = null,
            host = host,
            hostLastHeardMs = clockMs(),
        )
        replay.clear()
        endReason = null
        lastError = null
        phase = SessionPhase.ACTIVE
        connections.autoAcceptPolicy = ::acceptPolicy
        connections.stopDiscovery()
        startTicking()
        updateAdvert()
        publish()
        Result.success(sessionId)
    }

    /** Joins a session seen in [nearbySessions], attaching to the best host/relay advertising it. */
    suspend fun join(sessionId: Long, credential: JoinCredential): Result<Unit> = lock.withLock {
        if (inSession()) return Result.failure(IllegalStateException("Already in a session"))
        val me = identity()
        myNodeId = me.nodeId
        myName = me.displayName
        val target = bestAdvert(sessionId, maxDepthExclusive = config.maxDepth + 1)
            ?: return Result.failure(IllegalStateException("Session not found nearby"))
        replay.clear()
        endReason = null
        lastError = null
        startJoin(target, credential)
        Result.success(Unit)
    }

    /** Waits up to [timeoutMs] for the QR's session to appear nearby, then joins with its secret. */
    suspend fun joinWithInvite(invite: QrInvite, timeoutMs: Long = 20_000): Result<Unit> {
        startBrowsing().onFailure { return Result.failure(it) }
        withTimeoutOrNull(timeoutMs) { nearbySessions.first { list -> list.any { it.advert.sessionId == invite.sessionId } } }
            ?: return Result.failure(IllegalStateException("Session not found nearby"))
        return join(invite.sessionId, JoinCredential.QrSecret(invite.secret))
    }

    suspend fun leave() {
        lock.withLock {
            val a = active
            when {
                a == null -> end(EndReason.LEFT)
                a.host != null -> closeLocked(a)
                else -> {
                    runCatching { sendSealed(a, FrameType.SESSION_CONTROL, Control.Leave.encode(), signed = false) }
                    end(EndReason.LEFT)
                }
            }
        }
    }

    /** Resets an ENDED session back to IDLE. */
    fun dismiss() {
        if (phase == SessionPhase.ENDED) {
            phase = SessionPhase.IDLE
            endReason = null
            publish()
        }
    }

    fun sendAudio(packet: ByteArray, captureTimeMs: Long) {
        outgoingAudio.trySend(packet to captureTimeMs)
    }

    suspend fun requestFloor(priority: Boolean = false) = lock.withLock {
        val a = active ?: return@withLock
        val host = a.host
        if (host != null) {
            val me = a.members.first { it.nodeId == myNodeId }
            decideFloor(a, host, me, priority)
        } else {
            sendSealed(a, FrameType.FLOOR_REQUEST, Floor.Request(priority).encode(), signed = false)
        }
    }

    suspend fun releaseFloor() = lock.withLock {
        val a = active ?: return@withLock
        if (a.floor.holder != myNodeId) return@withLock
        val host = a.host
        if (host != null) {
            if (host.floor.release(myNodeId)) broadcastFloor(a, host)
        } else {
            sendSealed(a, FrameType.FLOOR_RELEASE, Floor.Release(a.floor.grantId).encode(), signed = false)
        }
    }

    suspend fun requestToSpeak() = lock.withLock {
        val a = active ?: return@withLock
        if (a.host == null) sendSealed(a, FrameType.SESSION_CONTROL, Control.SpeakRequest.encode(), signed = false)
    }

    // Host moderation ----------------------------------------------------------

    suspend fun setMuted(nodeId: Long, muted: Boolean) = hostAction { a, host ->
        updateRoster(a, host) { list -> list.map { if (it.nodeId == nodeId && it.role != Role.HOST) it.copy(muted = muted) else it } }
        if (muted && host.floor.revoke(nodeId)) broadcastFloor(a, host)
    }

    suspend fun setRole(nodeId: Long, role: Role) = hostAction { a, host ->
        if (role == Role.HOST || nodeId == myNodeId) return@hostAction
        host.speakRequests.remove(nodeId)
        updateRoster(a, host) { list -> list.map { if (it.nodeId == nodeId) it.copy(role = role) else it } }
        if (role == Role.LISTENER && host.floor.revoke(nodeId)) broadcastFloor(a, host)
    }

    suspend fun dismissSpeakRequest(nodeId: Long) = hostAction { _, host ->
        host.speakRequests.remove(nodeId)
    }

    /** Removes and bans a participant, then re-keys so they cannot decrypt anything further. */
    suspend fun remove(nodeId: Long) = hostAction { a, host ->
        if (nodeId == myNodeId) return@hostAction
        host.banned += nodeId
        host.rejoinTokens.remove(nodeId)
        host.memberKeys.remove(nodeId)
        host.speakRequests.remove(nodeId)
        if (host.floor.revoke(nodeId)) broadcastFloor(a, host)
        updateRoster(a, host) { list -> list.filterNot { it.nodeId == nodeId } }
        rekey(a, host)
        connections.peerForNode(nodeId)?.let { connections.disconnect(it.peer) }
    }

    suspend fun setLocked(locked: Boolean) = hostAction { a, host ->
        a.settings = a.settings.copy(locked = locked)
        updateRoster(a, host) { it }
        updateAdvert()
    }

    suspend fun setAllowSpeakRequests(allow: Boolean) = hostAction { a, host ->
        a.settings = a.settings.copy(allowSpeakRequests = allow)
        updateRoster(a, host) { it }
    }

    suspend fun setProfile(profile: AudioProfile) = hostAction { a, host ->
        a.settings = a.settings.copy(profile = profile)
        host.lastProfileChangeMs = clockMs()
        updateRoster(a, host) { it }
    }

    suspend fun transferHost(nodeId: Long) = hostAction { a, host ->
        val target = a.members.firstOrNull { it.nodeId == nodeId } ?: return@hostAction
        val targetKey = host.memberKeys[nodeId] ?: return@hostAction
        val newSigning = Crypto.newKeyPair()
        val myMemberKey = Crypto.randomBytes(32)
        val myRejoin = Crypto.randomBytes(16)
        val body = HandoverBody(
            epoch = host.epoch,
            sessionKey = host.sessionKey,
            signingPrivate = Crypto.encodePrivate(newSigning.private),
            signingPublic = Crypto.encodePublic(newSigning.public),
            joinSecret = host.joinSecret,
            pin = host.pin,
            memberKeys = host.memberKeys.filterKeys { it != nodeId } + (myNodeId to myMemberKey),
            rejoinTokens = host.rejoinTokens.filterKeys { it != nodeId } + (myNodeId to myRejoin),
            banned = host.banned,
            rosterVersion = a.rosterVersion,
            maxProfileId = host.maxProfile.id,
        )
        val sealed = Crypto.seal(targetKey, body.encode(), aad(a.id, "handover"))
        sendKeyExchange(a.id, KeyExchange.Handover(nodeId, sealed))
        sendSealed(a, FrameType.SESSION_CONTROL, Control.HostChanged(nodeId, Crypto.encodePublic(newSigning.public)).encode(), signed = true)

        val myNewRole = if (a.settings.mode == SessionMode.WALKIE_TALKIE) Role.SPEAKER else Role.LISTENER
        a.host = null
        a.hostNodeId = target.nodeId
        a.hostKey = newSigning.public
        a.memberKey = myMemberKey
        a.rejoinToken = myRejoin
        a.myRole = myNewRole
        a.members = a.members.map {
            when (it.nodeId) {
                myNodeId -> it.copy(role = myNewRole)
                nodeId -> it.copy(role = Role.HOST, muted = false)
                else -> it
            }
        }
        a.floor = FloorState()
    }

    suspend fun close() = hostAction { a, _ -> closeLocked(a) }

    fun invite(): QrInvite? {
        val a = active ?: return null
        val host = a.host ?: return null
        return QrInvite(a.id, a.settings.mode, host.joinSecret, a.settings.name, connections.transportKind)
    }

    // ---------------------------------------------------------------- joining

    private suspend fun startJoin(target: DiscoveredSession, credential: JoinCredential) {
        val j = Joining(
            sessionId = target.advert.sessionId,
            credential = credential,
            ephemeral = Crypto.newKeyPair(),
            nonce = Crypto.randomBytes(KeyExchange.NONCE_BYTES),
            peer = target.peer,
            depth = target.advert.depth + 1,
            startedMs = clockMs(),
        )
        joining = j
        if (active == null) phase = SessionPhase.JOINING
        connections.autoAcceptPolicy = ::acceptPolicy
        publish()
        if (connections.state.value.connected.none { it.peer == target.peer }) connections.connect(target.peer)
        scope.launch {
            val linked = withTimeoutOrNull(config.joinTimeoutMs) {
                connections.state.first { s -> s.connected.any { it.peer == target.peer } }
            }
            lock.withLock {
                if (joining !== j) return@withLock
                if (linked == null) {
                    failJoin(j, "Could not connect")
                    return@withLock
                }
                val request = KeyExchange.JoinRequest(
                    target = 0,
                    ephemeralPublic = Crypto.encodePublic(j.ephemeral.public),
                    nonce = j.nonce,
                    credential = credential.wire,
                    name = myName,
                )
                sendKeyExchange(j.sessionId, request, only = target.peer)
            }
            delay(config.joinTimeoutMs)
            lock.withLock { if (joining === j) failJoin(j, "No answer from host") }
        }
    }

    private fun failJoin(j: Joining, reason: String) {
        joining = null
        lastError = reason
        if (active == null) {
            phase = SessionPhase.ENDED
            endReason = EndReason.JOIN_FAILED
            connections.autoAcceptPolicy = null
            scope.launch { connections.disconnect(j.peer) }
        }
        _events.tryEmit(SessionEvent.JoinFailed(reason))
        publish()
    }

    // ---------------------------------------------------------------- inbound

    private suspend fun onFrame(rf: ReceivedFrame) {
        val f = rf.frame
        if (f.sourceId == myNodeId) return
        if (!dedup.firstSeen(f.sourceId, f.sequence, rf.arrivalMs)) return
        val a = active
        val sid = a?.id ?: joining?.sessionId ?: return
        if (f.sessionId != sid) return

        if (f.type == FrameType.KEY_EXCHANGE) {
            if (a != null) forward(rf)
            lock.withLock { onKeyExchange(rf) }
            return
        }
        if (a == null || !f.hasFlag(Frame.FLAG_ENCRYPTED)) return
        val sealedBody = a.cipher.open(f.payload, FrameCodec.associatedData(rf.raw)) ?: return
        forward(rf)
        if (!replay.getOrPut(f.sourceId) { ReplayWindow() }.accept(f.sequence)) return

        val now = rf.arrivalMs
        a.host?.let { host ->
            host.lastHeard[f.sourceId] = now
            host.highestSeq.merge(f.sourceId, f.sequence) { x, y -> maxOf(x, y) }
        }
        if (f.sourceId == a.hostNodeId) a.hostLastHeardMs = now

        val (signed, body, signature) = unpackSealed(sealedBody) ?: return
        if (signed && !Crypto.verify(a.hostKey, signature!!, signatureContext(f, body))) return
        if (signed && f.sourceId != a.hostNodeId) return

        if (f.type == FrameType.AUDIO) {
            onAudio(a, rf, body)
        } else {
            lock.withLock { if (active === a) onControl(a, f, body, signed) }
        }
    }

    private fun onAudio(a: Active, rf: ReceivedFrame, payload: ByteArray) {
        val f = rf.frame
        val now = rf.arrivalMs
        val allowed = f.sourceId == a.floor.holder || (f.sourceId == a.previousHolder && now < a.previousHolderUntil)
        if (!allowed) return
        if (a.members.firstOrNull { it.nodeId == f.sourceId }?.muted == true) return
        val captureLocal = if (f.hopCount == 0) {
            connections.peerForNode(f.sourceId)?.clockOffsetMs?.let { offset ->
                val localTruncated = f.timestampMs - offset.toInt().toUInt()
                now - (now.toUInt() - localTruncated).toInt()
            }
        } else {
            null
        }
        _audio.tryEmit(IncomingAudio(f.sourceId, payload, now, captureLocal))
    }

    private suspend fun onControl(a: Active, f: Frame, body: ByteArray, signed: Boolean) {
        val host = a.host
        when (f.type) {
            FrameType.FLOOR_REQUEST -> if (host != null) {
                val request = Floor.decodeRequest(body) ?: return
                val requester = a.members.firstOrNull { it.nodeId == f.sourceId } ?: return
                decideFloor(a, host, requester, request.priority)
            }

            FrameType.FLOOR_RELEASE -> if (host != null) {
                val release = Floor.decodeRelease(body) ?: return
                if (host.floor.release(f.sourceId, release.grantId)) broadcastFloor(a, host)
            }

            FrameType.FLOOR_GRANT -> if (signed && host == null) {
                val grant = Floor.decodeGrant(body) ?: return
                applyFloor(a, FloorState(grant.holder.takeIf { it != 0L }, grant.grantId, clockMs(), grant.maxTalkMs))
            }

            FrameType.FLOOR_DENY -> {
                val deny = Floor.decodeDeny(body) ?: return
                if (deny.target == myNodeId && f.sourceId == a.hostNodeId) _events.tryEmit(SessionEvent.FloorDenied(deny.reason))
            }

            FrameType.SESSION_CONTROL -> {
                val control = Control.decode(body) ?: return
                if (control.hostSigned && !signed) return
                onSessionControl(a, f, control)
            }

            else -> Unit
        }
    }

    private suspend fun onSessionControl(a: Active, f: Frame, control: Control) {
        val host = a.host
        when (control) {
            is Control.Roster -> if (host == null && control.version >= a.rosterVersion) {
                a.rosterVersion = control.version
                a.settings = control.settings
                a.members = control.members
                val me = control.members.firstOrNull { it.nodeId == myNodeId }
                if (me == null) {
                    end(EndReason.REMOVED)
                    return
                }
                a.myRole = me.role
                val holder = a.floor.holder
                if (holder != null && control.members.none { it.nodeId == holder }) applyFloor(a, FloorState())
                updateAdvert()
                publish()
            }

            Control.Closed -> if (host == null) end(EndReason.CLOSED_BY_HOST)

            is Control.HostChanged -> {
                val key = Crypto.decodePublic(control.signingKey) ?: return
                a.hostNodeId = control.newHost
                a.hostKey = key
                a.floor = FloorState()
                a.hostLastHeardMs = clockMs()
                a.members = a.members.map {
                    when {
                        it.nodeId == control.newHost -> it.copy(role = Role.HOST, muted = false)
                        it.role == Role.HOST -> it.copy(role = if (a.settings.mode == SessionMode.WALKIE_TALKIE) Role.SPEAKER else Role.LISTENER)
                        else -> it
                    }
                }
                if (control.newHost == myNodeId) a.pendingHandover?.let { becomeHost(a, it) }
                publish()
            }

            Control.Leave -> if (host != null) {
                host.memberKeys.remove(f.sourceId)
                host.speakRequests.remove(f.sourceId)
                if (host.floor.revoke(f.sourceId)) broadcastFloor(a, host)
                updateRoster(a, host) { list -> list.filterNot { it.nodeId == f.sourceId } }
            }

            is Control.Report -> if (host != null) {
                host.reports[f.sourceId] = Report(control, clockMs())
                val member = a.members.firstOrNull { it.nodeId == f.sourceId }
                if (member != null && member.depth != control.depth) {
                    a.members = a.members.map { if (it.nodeId == f.sourceId) it.copy(depth = control.depth) else it }
                    publish()
                }
            }

            Control.SpeakRequest -> if (host != null && a.settings.allowSpeakRequests) {
                if (a.members.any { it.nodeId == f.sourceId && it.role == Role.LISTENER } && host.speakRequests.add(f.sourceId)) {
                    _events.tryEmit(SessionEvent.SpeakRequested(f.sourceId))
                    publish()
                }
            }
        }
    }

    private suspend fun onKeyExchange(rf: ReceivedFrame) {
        val message = KeyExchange.decode(rf.frame.payload) ?: return
        val a = active
        val host = a?.host
        val forMe = message.target == myNodeId || (message.target == 0L && host != null)
        if (!forMe) return
        val source = rf.frame.sourceId
        when (message) {
            is KeyExchange.JoinRequest -> if (a != null && host != null) onJoinRequest(a, host, source, message)
            is KeyExchange.JoinProof -> if (a != null && host != null) onJoinProof(a, host, source, message)
            is KeyExchange.JoinChallenge -> joining?.let { onJoinChallenge(it, source, message) }
            is KeyExchange.JoinAccept -> joining?.let { onJoinAccept(it, message) }
            is KeyExchange.JoinReject -> joining?.let { failJoin(it, "Rejected: ${message.reason}") }
            is KeyExchange.Rekey -> if (a != null && source == a.hostNodeId) {
                val key = a.memberKey ?: return
                val body = Crypto.open(key, message.sealed, aad(a.id, "rekey"))?.let(RekeyBody::decode) ?: return
                a.cipher.install(body.epoch, body.key)
            }
            is KeyExchange.Handover -> if (a != null && source == a.hostNodeId) {
                val key = a.memberKey ?: return
                val body = Crypto.open(key, message.sealed, aad(a.id, "handover"))?.let(HandoverBody::decode) ?: return
                a.pendingHandover = body
                if (a.hostNodeId == myNodeId) becomeHost(a, body)
            }
        }
    }

    private suspend fun onJoinRequest(a: Active, host: HostData, joinerId: Long, request: KeyExchange.JoinRequest) {
        val reject = when {
            joinerId in host.banned -> RejectReason.BANNED
            a.settings.locked && request.credential != REJOIN_WIRE -> RejectReason.LOCKED
            a.members.size >= config.maxMembers && a.members.none { it.nodeId == joinerId } -> RejectReason.FULL
            host.pin != null && request.credential == JoinCredential.Open.wire -> RejectReason.PIN_REQUIRED
            else -> null
        }
        if (reject != null) {
            sendKeyExchange(a.id, KeyExchange.JoinReject(joinerId, reject))
            return
        }
        val joinerPublic = Crypto.decodePublic(request.ephemeralPublic) ?: return
        val ephemeral = Crypto.newKeyPair()
        val nonce = Crypto.randomBytes(KeyExchange.NONCE_BYTES)
        val transcript = transcript(a.id, joinerId, myNodeId, request.ephemeralPublic, Crypto.encodePublic(ephemeral.public), request.nonce, nonce)
        val shared = Crypto.ecdh(ephemeral.private, joinerPublic)
        host.pending[joinerId] = PendingJoin(joinerId, request.name, transcript, shared, clockMs())
        sendKeyExchange(a.id, KeyExchange.JoinChallenge(joinerId, Crypto.encodePublic(ephemeral.public), nonce))
    }

    private suspend fun onJoinChallenge(j: Joining, hostId: Long, challenge: KeyExchange.JoinChallenge) {
        if (j.transcript != null) return
        val hostPublic = Crypto.decodePublic(challenge.ephemeralPublic) ?: return
        val transcript = transcript(j.sessionId, myNodeId, hostId, Crypto.encodePublic(j.ephemeral.public), challenge.ephemeralPublic, j.nonce, challenge.nonce)
        val admission = admissionKey(j.sessionId, j.credential)
        val shared = Crypto.ecdh(j.ephemeral.private, hostPublic)
        j.transcript = transcript
        j.memberKey = Crypto.hkdf(shared + admission, transcript, "bluecom-member-key")
        val mac = Crypto.hmac(admission, "joiner".toByteArray(), transcript)
        sendKeyExchange(j.sessionId, KeyExchange.JoinProof(hostId, j.credential.wire, mac))
    }

    private suspend fun onJoinProof(a: Active, host: HostData, joinerId: Long, proof: KeyExchange.JoinProof) {
        val pending = host.pending.remove(joinerId) ?: return
        val admission = when (proof.credential) {
            JoinCredential.Open.wire -> if (host.pin == null) admissionKey(a.id, JoinCredential.Open) else null
            1 -> admissionKey(a.id, JoinCredential.QrSecret(host.joinSecret))
            2 -> host.pin?.let { admissionKey(a.id, JoinCredential.Pin(it)) }
            REJOIN_WIRE -> host.rejoinTokens[joinerId]?.let { admissionKey(a.id, JoinCredential.Rejoin(it)) }
            else -> null
        }
        val expected = admission?.let { Crypto.hmac(it, "joiner".toByteArray(), pending.transcript) }
        if (expected == null || !Crypto.constantTimeEquals(expected, proof.mac)) {
            sendKeyExchange(a.id, KeyExchange.JoinReject(joinerId, RejectReason.BAD_CREDENTIAL))
            return
        }
        if (a.settings.locked && proof.credential != REJOIN_WIRE) {
            sendKeyExchange(a.id, KeyExchange.JoinReject(joinerId, RejectReason.LOCKED))
            return
        }
        val memberKey = Crypto.hkdf(pending.shared + admission, pending.transcript, "bluecom-member-key")
        host.memberKeys[joinerId] = memberKey
        val rejoin = host.rejoinTokens.getOrPut(joinerId) { Crypto.randomBytes(16) }
        val existing = a.members.firstOrNull { it.nodeId == joinerId }
        val role = existing?.role ?: if (a.settings.mode == SessionMode.WALKIE_TALKIE) Role.SPEAKER else Role.LISTENER
        val minSequence = (host.highestSeq[joinerId] ?: 0u).toInt() + 1
        val newVersion = a.rosterVersion + 1
        val welcome = Welcome(host.epoch, host.sessionKey, Crypto.encodePublic(host.signing.public), rejoin, minSequence, role, myNodeId, newVersion, a.settings)
        sendKeyExchange(a.id, KeyExchange.JoinAccept(joinerId, Crypto.seal(memberKey, welcome.encode(), pending.transcript)))
        host.lastHeard[joinerId] = clockMs()
        updateRoster(a, host) { list ->
            list.filterNot { it.nodeId == joinerId } + (existing ?: Member(joinerId, pending.name, role))
        }
    }

    private suspend fun onJoinAccept(j: Joining, accept: KeyExchange.JoinAccept) {
        val key = j.memberKey ?: return
        val transcript = j.transcript ?: return
        val welcome = Crypto.open(key, accept.sealedWelcome, transcript)?.let(Welcome::decode)
        if (welcome == null) {
            failJoin(j, "Invalid answer from host")
            return
        }
        val hostKey = Crypto.decodePublic(welcome.hostSigningKey) ?: return
        joining = null
        connections.bumpSequence(welcome.minSequence.toUInt())
        val existing = active
        if (existing != null && existing.id == j.sessionId) {
            existing.cipher.install(welcome.epoch, welcome.sessionKey)
            existing.hostKey = hostKey
            existing.hostNodeId = welcome.hostNodeId
            existing.memberKey = key
            existing.rejoinToken = welcome.rejoinToken
            existing.depth = j.depth
            existing.parent = j.peer
            existing.hostLastHeardMs = clockMs()
        } else {
            active = Active(
                id = j.sessionId,
                settings = welcome.settings,
                hostNodeId = welcome.hostNodeId,
                hostKey = hostKey,
                cipher = EpochCipher(clockMs).apply { install(welcome.epoch, welcome.sessionKey) },
                members = listOf(Member(myNodeId, myName, welcome.role, depth = j.depth)),
                rosterVersion = welcome.rosterVersion,
                myRole = welcome.role,
                memberKey = key,
                rejoinToken = welcome.rejoinToken,
                depth = j.depth,
                parent = j.peer,
                host = null,
                hostLastHeardMs = clockMs(),
            )
        }
        phase = SessionPhase.ACTIVE
        connections.stopDiscovery()
        startTicking()
        updateAdvert()
        publish()
    }

    private fun becomeHost(a: Active, body: HandoverBody) {
        val signingPrivate = Crypto.decodePrivate(body.signingPrivate) ?: return
        val signingPublic = Crypto.decodePublic(body.signingPublic) ?: return
        val host = HostData(
            signing = KeyPair(signingPublic, signingPrivate),
            joinSecret = body.joinSecret,
            pin = body.pin,
            memberKeys = body.memberKeys.toMutableMap(),
            rejoinTokens = body.rejoinTokens.toMutableMap(),
            banned = body.banned.toMutableSet(),
            floor = FloorController(a.settings.mode),
            epoch = body.epoch,
            sessionKey = body.sessionKey,
            maxProfile = AudioProfile.fromId(body.maxProfileId) ?: a.settings.profile,
        )
        val now = clockMs()
        a.members.forEach { host.lastHeard[it.nodeId] = now }
        a.pendingHandover = null
        a.host = host
        a.myRole = Role.HOST
        a.memberKey = null
        a.parent = null
        a.depth = 0
        a.rosterVersion = maxOf(a.rosterVersion, body.rosterVersion)
        a.members = a.members.map { if (it.nodeId == myNodeId) it.copy(role = Role.HOST, muted = false, depth = 0) else it }
        _events.tryEmit(SessionEvent.BecameHost)
        scope.launch {
            lock.withLock {
                if (active === a) {
                    updateRoster(a, host) { it }
                    broadcastFloor(a, host)
                    updateAdvert()
                }
            }
        }
        publish()
    }

    // ---------------------------------------------------------------- host helpers

    private suspend fun hostAction(block: suspend (Active, HostData) -> Unit) {
        lock.withLock {
            val a = active ?: return
            val host = a.host ?: return
            block(a, host)
            publish()
        }
    }

    private suspend fun decideFloor(a: Active, host: HostData, requester: Member, priority: Boolean) {
        val holderRole = host.floor.state.holder?.let { h -> a.members.firstOrNull { it.nodeId == h }?.role }
        when (val decision = host.floor.request(requester, priority, holderRole, clockMs())) {
            is FloorController.Decision.Granted -> broadcastFloor(a, host)
            is FloorController.Decision.Denied ->
                if (requester.nodeId == myNodeId) {
                    _events.tryEmit(SessionEvent.FloorDenied(decision.reason))
                } else {
                    sendSealed(a, FrameType.FLOOR_DENY, Floor.Deny(requester.nodeId, decision.reason).encode(), signed = false)
                }
        }
    }

    private suspend fun broadcastFloor(a: Active, host: HostData) {
        val s = host.floor.state
        sendSealed(a, FrameType.FLOOR_GRANT, Floor.Grant(s.holder ?: 0L, s.grantId, s.maxTalkMs).encode(), signed = true)
        applyFloor(a, s.copy(sinceMs = clockMs()))
    }

    private fun applyFloor(a: Active, floor: FloorState) {
        val previous = a.floor.holder
        if (previous != floor.holder) {
            a.previousHolder = previous
            a.previousHolderUntil = clockMs() + HOLDER_GRACE_MS
        }
        a.floor = floor
        publish()
    }

    private suspend fun updateRoster(a: Active, host: HostData, transform: (List<Member>) -> List<Member>) {
        a.members = transform(a.members)
        a.rosterVersion++
        host.lastRosterMs = clockMs()
        sendSealed(a, FrameType.SESSION_CONTROL, Control.Roster(a.rosterVersion, a.settings, a.members).encode(), signed = true)
        publish()
    }

    private suspend fun rekey(a: Active, host: HostData) {
        host.epoch++
        host.sessionKey = Crypto.randomBytes(32)
        val body = RekeyBody(host.epoch, host.sessionKey).encode()
        host.memberKeys.forEach { (nodeId, key) ->
            if (a.members.any { it.nodeId == nodeId }) {
                sendKeyExchange(a.id, KeyExchange.Rekey(nodeId, Crypto.seal(key, body, aad(a.id, "rekey"))))
            }
        }
        // The previous epoch stays decryptable for the cipher's grace period, so in-flight frames survive.
        a.cipher.install(host.epoch, host.sessionKey)
    }

    private suspend fun closeLocked(a: Active) {
        runCatching { sendSealed(a, FrameType.SESSION_CONTROL, Control.Closed.encode(), signed = true) }
        delay(CLOSE_FLUSH_MS)
        end(EndReason.LEFT)
    }

    // ---------------------------------------------------------------- periodic work

    private fun startTicking() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(config.tickMs)
                runCatching { lock.withLock { tick() } }
            }
        }
    }

    private suspend fun tick() {
        val a = active ?: return
        val now = clockMs()
        val host = a.host
        if (host != null) hostTick(a, host, now) else memberTick(a, now)
        cleanupStrangerLinks(a, now)
        updateAdvert()
        publish()
    }

    private suspend fun hostTick(a: Active, host: HostData, now: Long) {
        if (host.floor.expire(now)) broadcastFloor(a, host)
        host.pending.values.removeAll { now - it.atMs > config.joinTimeoutMs }

        val silent = a.members.filter { it.nodeId != myNodeId && now - (host.lastHeard[it.nodeId] ?: now) > config.memberTimeoutMs }
        if (silent.isNotEmpty()) {
            silent.forEach { m ->
                if (host.floor.revoke(m.nodeId)) broadcastFloor(a, host)
                host.speakRequests.remove(m.nodeId)
            }
            updateRoster(a, host) { list -> list.filterNot { m -> silent.any { it.nodeId == m.nodeId } } }
        } else if (now - host.lastRosterMs >= config.rosterIntervalMs) {
            updateRoster(a, host) { it }
        }
        adaptProfile(a, host, now)
    }

    /** Steps the shared audio profile down on sustained loss and back up when listeners report clean audio. */
    private suspend fun adaptProfile(a: Active, host: HostData, now: Long) {
        if (now - host.lastProfileChangeMs < PROFILE_HOLD_MS) return
        val fresh = host.reports.values.filter { now - it.atMs < config.reportIntervalMs * 3 }
        if (fresh.isEmpty()) return
        val worst = fresh.maxOf { it.report.lossPermille }
        val current = a.settings.profile
        val next = when {
            worst > LOSS_STEP_DOWN_PERMILLE -> current.lower()
            worst < LOSS_STEP_UP_PERMILLE && current.ordinal < host.maxProfile.ordinal -> current.higher()
            else -> current
        }
        if (next != current) {
            a.settings = a.settings.copy(profile = next)
            host.lastProfileChangeMs = now
            updateRoster(a, host) { it }
        }
    }

    private suspend fun memberTick(a: Active, now: Long) {
        val links = connections.state.value.connected
        val parent = a.parent
        val lostParent = if (parent != null) links.none { it.peer == parent } else links.isEmpty()

        if (phase == SessionPhase.ACTIVE && lostParent) {
            phase = SessionPhase.RECONNECTING
            a.reconnectStartedMs = now
            connections.startDiscovery()
        }
        if (phase == SessionPhase.RECONNECTING) {
            if (now - a.reconnectStartedMs > config.reconnectTimeoutMs) {
                end(EndReason.CONNECTION_LOST)
                return
            }
            val token = a.rejoinToken
            if (joining == null && token != null) {
                // Only shallower nodes: never attach to one of our own descendants.
                bestAdvert(a.id, maxDepthExclusive = a.depth)?.let { startJoin(it, JoinCredential.Rejoin(token)) }
            }
            return
        }

        if (now - a.lastReportMs >= config.reportIntervalMs) {
            a.lastReportMs = now
            val report = Control.Report(
                lossPermille = (receiverLoss() * 1000).toInt().coerceIn(0, 1000),
                depth = a.depth,
                battery = battery()?.bucket ?: 0,
                children = childCount(a),
            )
            sendSealed(a, FrameType.SESSION_CONTROL, report.encode(), signed = false)
        }
    }

    /** Drops links from nodes that never became members (failed or abandoned joins). */
    private suspend fun cleanupStrangerLinks(a: Active, now: Long) {
        val links = connections.state.value.connected
        linkFirstSeen.keys.retainAll(links.map { it.peer }.toSet())
        for (link in links) {
            val first = linkFirstSeen.getOrPut(link.peer) { now }
            val known = link.nodeId != null && a.members.any { it.nodeId == link.nodeId }
            if (!known && link.peer != a.parent && now - first > config.strangerLinkTimeoutMs) {
                connections.disconnect(link.peer)
            }
        }
    }

    private fun childCount(a: Active): Int {
        val links = connections.state.value.connected.size
        return if (a.parent != null) (links - 1).coerceAtLeast(0) else links
    }

    private suspend fun updateAdvert() {
        val desired = desiredAdvert()
        if (desired == currentAdvert) return
        currentAdvert = desired
        if (desired == null) connections.stopAdvertising() else connections.startAdvertising(desired)
    }

    private fun desiredAdvert(): String? {
        val a = active ?: return null
        if (phase != SessionPhase.ACTIVE) return null
        val isHost = a.host != null
        val batteryInfo = battery()
        if (!isHost && (!relayEnabled || a.depth >= config.maxDepth || batteryInfo?.canRelay == false)) return null
        val free = config.maxChildren - childCount(a)
        if (free <= 0) return null
        val hostName = a.members.firstOrNull { it.nodeId == a.hostNodeId }?.name.orEmpty()
        return SessionAdvert(
            mode = a.settings.mode,
            sessionId = a.id,
            depth = a.depth,
            freeSlots = free,
            batteryBucket = batteryInfo?.bucket ?: 2,
            pinProtected = a.settings.pinProtected,
            locked = a.settings.locked,
            sessionName = a.settings.name,
            hostName = hostName,
        ).encode()
    }

    private fun acceptPolicy(pending: PendingConnection): Boolean {
        val j = joining
        if (!pending.incoming) return j != null && pending.peer == j.peer
        val a = active ?: return false
        return phase == SessionPhase.ACTIVE && currentAdvert != null && childCount(a) < config.maxChildren
    }

    private fun bestAdvert(sessionId: Long, maxDepthExclusive: Int): DiscoveredSession? =
        nearbySessions.value
            .filter { it.advert.sessionId == sessionId && it.advert.freeSlots > 0 && it.advert.depth < maxDepthExclusive }
            .minByOrNull { it.advert.score() }

    // ---------------------------------------------------------------- outbound

    private suspend fun sendSealed(a: Active, type: FrameType, body: ByteArray, signed: Boolean, timestampMs: Long = clockMs()) {
        val template = connections.newFrame(type, a.id, flags = Frame.FLAG_ENCRYPTED, hopLimit = config.hopLimit, timestampMs = timestampMs)
        val plaintext = if (signed) {
            val host = a.host ?: error("only the host signs")
            byteArrayOf(SIGNED) + Signed.wrap(body, Crypto.sign(host.signing.private, signatureContext(template, body)))
        } else {
            byteArrayOf(UNSIGNED) + body
        }
        val aad = FrameCodec.associatedData(template, EpochCipher.sealedSize(plaintext.size))
        val frame = template.copy(payload = a.cipher.seal(plaintext, aad))
        connections.broadcastEncoded(FrameCodec.encode(frame))
    }

    private suspend fun sendKeyExchange(sessionId: Long, message: KeyExchange, only: PeerId? = null) {
        val frame = connections.newFrame(FrameType.KEY_EXCHANGE, sessionId, message.encode(), hopLimit = config.hopLimit)
        val bytes = FrameCodec.encode(frame)
        if (only != null) connections.sendEncoded(only, bytes, frame.type) else connections.broadcastEncoded(bytes)
    }

    private suspend fun forward(rf: ReceivedFrame) {
        val f = rf.frame
        if (f.hopLimit <= 0 || connections.state.value.connected.size < 2) return
        val bytes = rf.raw.copyOf()
        bytes[FrameCodec.HOP_LIMIT_OFFSET] = (f.hopLimit - 1).toByte()
        bytes[FrameCodec.HOP_COUNT_OFFSET] = minOf(f.hopCount + 1, 255).toByte()
        connections.broadcastEncoded(bytes, except = rf.peer)
    }

    // ---------------------------------------------------------------- misc

    private suspend fun end(reason: EndReason) {
        tickJob?.cancel()
        tickJob = null
        active = null
        joining = null
        currentAdvert = null
        linkFirstSeen.clear()
        connections.autoAcceptPolicy = null
        connections.stopAll()
        phase = SessionPhase.ENDED
        endReason = reason
        _events.tryEmit(SessionEvent.Ended(reason))
        publish()
    }

    private fun inSession() = phase == SessionPhase.ACTIVE || phase == SessionPhase.JOINING || phase == SessionPhase.RECONNECTING

    private fun publish() {
        val a = active
        val host = a?.host
        _state.value = SessionState(
            phase = phase,
            sessionId = a?.id ?: joining?.sessionId,
            settings = a?.settings,
            myNodeId = myNodeId,
            myRole = a?.myRole,
            hostNodeId = a?.hostNodeId,
            members = a?.members.orEmpty(),
            floor = a?.floor ?: FloorState(),
            speakRequests = host?.speakRequests?.toList().orEmpty(),
            depth = a?.depth ?: 0,
            relayChildren = a?.let { if (connections.state.value.connected.isEmpty()) 0 else childCount(it) } ?: 0,
            hostReachable = a == null || host != null || clockMs() - a.hostLastHeardMs < config.hostTimeoutMs,
            endReason = endReason,
            error = lastError,
        )
    }

    private fun unpackSealed(plaintext: ByteArray): Triple<Boolean, ByteArray, ByteArray?>? {
        if (plaintext.isEmpty()) return null
        val rest = plaintext.copyOfRange(1, plaintext.size)
        return when (plaintext[0]) {
            UNSIGNED -> Triple(false, rest, null)
            SIGNED -> Signed.unwrap(rest)?.let { (body, sig) -> Triple(true, body, sig) }
            else -> null
        }
    }

    private fun signatureContext(frame: Frame, body: ByteArray): ByteArray = WireWriter()
        .u64(frame.sessionId).u64(frame.sourceId).u32(frame.sequence.toInt()).u8(frame.type.wire).bytes(body)
        .toByteArray()

    private fun transcript(sessionId: Long, joiner: Long, host: Long, joinerKey: ByteArray, hostKey: ByteArray, joinerNonce: ByteArray, hostNonce: ByteArray) =
        Crypto.sha256("bluecom-join-v1".toByteArray(), longBytes(sessionId), longBytes(joiner), longBytes(host), joinerKey, hostKey, joinerNonce, hostNonce)

    private fun admissionKey(sessionId: Long, credential: JoinCredential): ByteArray {
        val salt = longBytes(sessionId)
        return when (credential) {
            JoinCredential.Open -> Crypto.hkdf(ByteArray(32), salt, "bluecom-admit-open")
            is JoinCredential.QrSecret -> Crypto.hkdf(credential.secret, salt, "bluecom-admit-qr")
            is JoinCredential.Pin -> Crypto.hkdf(credential.pin.toByteArray(Charsets.UTF_8), salt, "bluecom-admit-pin")
            is JoinCredential.Rejoin -> Crypto.hkdf(credential.token, salt, "bluecom-admit-rejoin")
        }
    }

    private fun aad(sessionId: Long, purpose: String) = longBytes(sessionId) + purpose.toByteArray()

    private fun longBytes(v: Long) = ByteBuffer.allocate(8).putLong(v).array()

    private fun nonZeroRandom(): Long {
        var v: Long
        do v = Crypto.random.nextLong() while (v == 0L)
        return v
    }

    private companion object {
        const val REJOIN_WIRE = 3
        const val UNSIGNED: Byte = 0
        const val SIGNED: Byte = 1
        const val HOLDER_GRACE_MS = 500L
        const val CLOSE_FLUSH_MS = 300L
        const val PROFILE_HOLD_MS = 15_000L
        const val LOSS_STEP_DOWN_PERMILLE = 80
        const val LOSS_STEP_UP_PERMILLE = 20
    }
}
