package com.bluecom.app.ui.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluecom.app.session.Notice
import com.bluecom.app.session.SessionController
import com.bluecom.audio.AudioEngineState
import com.bluecom.audio.AudioRoute
import com.bluecom.audio.SourceStats
import com.bluecom.media.AudioProfile
import com.bluecom.session.Role
import com.bluecom.session.SessionState
import com.bluecom.transport.ConnectionState
import com.bluecom.transport.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SessionViewModel @Inject constructor(
    private val controller: SessionController,
    connections: ConnectionManager,
) : ViewModel() {
    val state: StateFlow<SessionState> = controller.state
    val links: StateFlow<ConnectionState> = connections.state
    val talkRequested: StateFlow<Boolean> = controller.talkRequested
    val audio: StateFlow<AudioEngineState> = controller.audio.state
    val routes: StateFlow<List<AudioRoute>> = controller.audio.router.routes
    val selectedRoute: StateFlow<AudioRoute?> = controller.audio.router.selected
    val sourceStats: StateFlow<List<SourceStats>> = controller.sourceStats
    val notices: SharedFlow<Notice> = controller.notices

    var volume: Float
        get() = controller.audio.playbackGain
        set(value) = controller.setPlaybackVolume(value)

    var speakerMuted: Boolean
        get() = controller.audio.playbackMuted
        set(value) = controller.setPlaybackMuted(value)

    fun inviteText(): String? = controller.session.invite()?.encode()

    fun talk(on: Boolean) = controller.setTalking(on)
    fun priorityTalk() = controller.requestPriorityTalk()
    fun leave() = controller.leave()
    fun dismissEnded() = controller.dismissEnded()
    fun selectRoute(route: AudioRoute) = controller.audio.router.select(route)

    fun requestToSpeak() = launch { controller.session.requestToSpeak() }
    fun setMuted(nodeId: Long, muted: Boolean) = launch { controller.session.setMuted(nodeId, muted) }
    fun setRole(nodeId: Long, role: Role) = launch { controller.session.setRole(nodeId, role) }
    fun dismissRequest(nodeId: Long) = launch { controller.session.dismissSpeakRequest(nodeId) }
    fun remove(nodeId: Long) = launch { controller.session.remove(nodeId) }
    fun transferHost(nodeId: Long) = launch { controller.session.transferHost(nodeId) }
    fun setLocked(locked: Boolean) = launch { controller.session.setLocked(locked) }
    fun setAllowSpeakRequests(allow: Boolean) = launch { controller.session.setAllowSpeakRequests(allow) }
    fun setProfile(profile: AudioProfile) = launch { controller.session.setProfile(profile) }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
