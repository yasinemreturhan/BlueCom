package com.bluecom.app.session

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.bluecom.app.data.RecentSession
import com.bluecom.app.data.RecentSessionDao
import com.bluecom.app.data.UserPreferencesRepository
import com.bluecom.app.di.ApplicationScope
import com.bluecom.app.service.SessionService
import com.bluecom.audio.AudioEngine
import com.bluecom.audio.NoiseReduction
import com.bluecom.audio.SourceStats
import com.bluecom.media.AudioPacket
import com.bluecom.session.DenyReason
import com.bluecom.session.JoinCredential
import com.bluecom.session.QrInvite
import com.bluecom.session.Role
import com.bluecom.session.SessionEvent
import com.bluecom.session.SessionManager
import com.bluecom.session.SessionMode
import com.bluecom.session.SessionPhase
import com.bluecom.session.SessionState
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.SwitchableTransport
import com.bluecom.transport.TransportKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

sealed interface Notice {
    data class FloorDenied(val reason: DenyReason) : Notice
    data class JoinFailed(val reason: String) : Notice
    data class AudioProblem(val message: String) : Notice
    data object HeadsetUnplugged : Notice
    data object AudioFocusLost : Notice
    data object BecameHost : Notice
    data class SpeakRequest(val name: String) : Notice
}

/**
 * Glue between the session protocol and the audio engine: starts/stops audio and the foreground
 * service with the session, turns push-to-talk into floor requests and capture, feeds received
 * audio into the jitter buffers and reports receive quality back to the host.
 */
@Singleton
class SessionController @Inject constructor(
    @ApplicationContext private val context: Context,
    val session: SessionManager,
    private val connections: ConnectionManager,
    private val transport: SwitchableTransport,
    val audio: AudioEngine,
    private val preferences: UserPreferencesRepository,
    private val recent: RecentSessionDao,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _talkRequested = MutableStateFlow(false)
    val talkRequested: StateFlow<Boolean> = _talkRequested.asStateFlow()

    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()

    private val _sourceStats = MutableStateFlow<List<SourceStats>>(emptyList())
    val sourceStats: StateFlow<List<SourceStats>> = _sourceStats.asStateFlow()

    val state: StateFlow<SessionState> get() = session.state

    private var audioRunning = false

    @Volatile private var noiseReduction = NoiseReduction.STRONG
    private var recordedSessionId: Long? = null

    init {
        session.receiverLoss = { audio.sourceStats().maxOfOrNull { it.jitter.lossRatio } ?: 0.0 }
        audio.router.onFocusLost = {
            scope.launch {
                if (_talkRequested.value) stopTalking()
                _notices.tryEmit(Notice.AudioFocusLost)
            }
        }
        audio.router.onHeadsetUnplugged = {
            audio.playbackMuted = true
            _notices.tryEmit(Notice.HeadsetUnplugged)
        }
        scope.launch {
            session.audio.collect { incoming ->
                AudioPacket.decode(incoming.payload)?.let {
                    audio.onAudioReceived(incoming.sourceId, it, incoming.arrivalMs, incoming.captureLocalMs)
                }
            }
        }
        scope.launch { session.state.collect(::onSessionState) }
        scope.launch { session.events.collect(::onEvent) }
        scope.launch {
            audio.state.collect { s -> s.error?.let { _notices.tryEmit(Notice.AudioProblem(it)) } }
        }
        scope.launch {
            preferences.settings.collect {
                applyRelayPolicy(it.relayEnabled)
                noiseReduction = it.noiseReduction
            }
        }
        scope.launch {
            while (isActive) {
                delay(STATS_INTERVAL_MS)
                _sourceStats.value = if (audioRunning) audio.sourceStats() else emptyList()
            }
        }
    }

    /** Selects the transport for the next session; refuses while a session is running. */
    suspend fun prepareTransport(required: TransportKind? = null): Result<TransportKind> {
        if (inSession()) return Result.success(transport.kind)
        val settings = preferences.settings.first()
        val kind = required?.takeIf { transport.capabilitiesOf(it)?.available == true }
            ?: required?.let { return Result.failure(IllegalStateException("${it.name} is not available on this phone")) }
            ?: transport.resolve(settings.transport)
            ?: return Result.failure(IllegalStateException("No usable radio transport on this phone"))
        transport.select(kind)
        connections.refreshCapabilities()
        applyRelayPolicy(settings.relayEnabled)
        return Result.success(kind)
    }

    suspend fun create(mode: SessionMode, name: String, pin: String?): Result<Long> {
        prepareTransport().onFailure { return Result.failure(it) }
        val profile = preferences.settings.first().audioProfile
        return session.create(mode, name, pin, profile)
    }

    suspend fun startBrowsing(): Result<Unit> {
        prepareTransport().onFailure { return Result.failure(it) }
        return session.startBrowsing()
    }

    suspend fun stopBrowsing() = session.stopBrowsing()

    suspend fun join(sessionId: Long, credential: JoinCredential) = session.join(sessionId, credential)

    suspend fun joinWithInvite(invite: QrInvite): Result<Unit> {
        prepareTransport(invite.transport).onFailure { return Result.failure(it) }
        return session.joinWithInvite(invite)
    }

    /** Push-to-talk press/release (also the Tour Guide broadcast toggle). */
    fun setTalking(talking: Boolean) {
        scope.launch { if (talking) startTalking() else stopTalking() }
    }

    fun requestPriorityTalk() {
        scope.launch {
            _talkRequested.value = true
            session.requestFloor(priority = true)
        }
    }

    private suspend fun startTalking() {
        if (!audio.hasMicPermission()) {
            _notices.tryEmit(Notice.AudioProblem("Microphone permission not granted"))
            return
        }
        _talkRequested.value = true
        if (session.state.value.iHoldFloor) syncTransmit(session.state.value) else session.requestFloor()
    }

    private suspend fun stopTalking() {
        _talkRequested.value = false
        audio.stopTransmit()
        session.releaseFloor()
    }

    fun leave() {
        scope.launch {
            stopTalking()
            session.leave()
        }
    }

    fun dismissEnded() = session.dismiss()

    fun setPlaybackVolume(gain: Float) {
        audio.playbackGain = gain
    }

    fun setPlaybackMuted(muted: Boolean) {
        audio.playbackMuted = muted
    }

    private fun onSessionState(s: SessionState) {
        when (s.phase) {
            SessionPhase.ACTIVE, SessionPhase.RECONNECTING -> {
                if (!audioRunning) {
                    audio.start()
                        .onSuccess { audioRunning = true }
                        .onFailure { _notices.tryEmit(Notice.AudioProblem(it.message ?: "Audio unavailable")) }
                    // Fails if the app is already in the background (Android 12+); the session still runs while visible.
                    runCatching { ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java)) }
                }
                val id = s.sessionId
                if (id != null && recordedSessionId != id && s.settings != null) {
                    recordedSessionId = id
                    scope.launch {
                        recent.upsert(
                            RecentSession(id, s.settings!!.name, s.settings!!.mode.name, s.myRole?.name.orEmpty(), System.currentTimeMillis()),
                        )
                    }
                }
                syncTransmit(s)
            }

            SessionPhase.IDLE, SessionPhase.ENDED, SessionPhase.JOINING -> {
                if (audioRunning && s.phase != SessionPhase.JOINING) {
                    audio.stop()
                    audioRunning = false
                    _talkRequested.value = false
                    recordedSessionId = null
                    context.stopService(Intent(context, SessionService::class.java))
                }
            }
        }
    }

    private fun syncTransmit(s: SessionState) {
        val shouldTransmit = _talkRequested.value && s.iHoldFloor && s.phase == SessionPhase.ACTIVE
        val transmitting = audio.state.value.transmitting
        when {
            shouldTransmit && !transmitting -> {
                val profile = s.settings?.profile ?: return
                audio.startTransmit(profile, noiseReduction) { packet, captureMs -> session.sendAudio(packet.encode(), captureMs) }
                    .onFailure { _notices.tryEmit(Notice.AudioProblem(it.message ?: "Microphone unavailable")) }
            }
            !shouldTransmit && transmitting -> audio.stopTransmit()
        }
        // The host took the floor away (timeout, preemption, mute): stop wanting to talk.
        if (_talkRequested.value && !s.iHoldFloor && transmitting) _talkRequested.value = false
    }

    private fun onEvent(event: SessionEvent) {
        when (event) {
            is SessionEvent.FloorDenied -> {
                _talkRequested.value = false
                _notices.tryEmit(Notice.FloorDenied(event.reason))
            }
            is SessionEvent.JoinFailed -> _notices.tryEmit(Notice.JoinFailed(event.reason))
            is SessionEvent.SpeakRequested -> {
                val name = session.state.value.members.firstOrNull { it.nodeId == event.nodeId }?.name.orEmpty()
                _notices.tryEmit(Notice.SpeakRequest(name))
            }
            SessionEvent.BecameHost -> _notices.tryEmit(Notice.BecameHost)
            is SessionEvent.Ended -> Unit
        }
    }

    /** Wi-Fi Direct phones belong to a single group, so they cannot relay to a second hop. */
    private fun applyRelayPolicy(userAllows: Boolean) {
        session.relayEnabled = userAllows && transport.kind != TransportKind.WIFI_DIRECT
    }

    private fun inSession(): Boolean = session.state.value.phase.let {
        it == SessionPhase.ACTIVE || it == SessionPhase.JOINING || it == SessionPhase.RECONNECTING
    }

    fun memberName(nodeId: Long?): String? = session.state.value.members.firstOrNull { it.nodeId == nodeId }?.name

    fun canTalk(s: SessionState): Boolean = s.me?.let { !it.muted && it.role != Role.LISTENER } ?: false

    companion object {
        private const val STATS_INTERVAL_MS = 1_000L
    }
}
