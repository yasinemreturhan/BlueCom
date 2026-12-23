package com.bluecom.app.ui.lobby

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluecom.app.data.UserPreferencesRepository
import com.bluecom.app.session.Notice
import com.bluecom.app.session.SessionController
import com.bluecom.session.DiscoveredSession
import com.bluecom.session.JoinCredential
import com.bluecom.session.QrInvite
import com.bluecom.session.SessionMode
import com.bluecom.session.SessionState
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.TransportKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LobbyViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val controller: SessionController,
    connections: ConnectionManager,
    private val preferences: UserPreferencesRepository,
) : ViewModel() {

    val mode: SessionMode = SessionMode.fromCode(savedState.get<String>("mode")?.firstOrNull() ?: 'W') ?: SessionMode.WALKIE_TALKIE

    val session: StateFlow<SessionState> = controller.state
    val notices: SharedFlow<Notice> = controller.notices

    /** One entry per session (the best host/relay to attach to), for this screen's mode. */
    val sessions: StateFlow<List<DiscoveredSession>> = controller.session.nearbySessions
        .map { list ->
            list.filter { it.advert.mode == mode }
                .groupBy { it.advert.sessionId }
                .map { (_, entries) -> entries.minBy { it.advert.score() } }
                .sortedBy { it.advert.sessionName }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val transport: StateFlow<TransportKind?> = connections.state
        .map { it.transport?.kind }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val defaultName: StateFlow<String> = preferences.displayName.map { name ->
        if (name.isBlank()) "" else if (mode == SessionMode.TOUR_GUIDE) "$name Tour" else "$name Group"
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    init {
        // Creates the node id (and with it the default display name) on first use.
        viewModelScope.launch { preferences.identity() }
    }

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun startBrowsing() = launch { controller.startBrowsing().onFailure { _error.value = it.message } }

    fun stopBrowsing() = launch { controller.stopBrowsing() }

    fun create(name: String, pin: String?) = launch {
        _error.value = null
        controller.create(mode, name, pin?.takeIf { it.isNotBlank() }).onFailure { _error.value = it.message }
    }

    fun join(session: DiscoveredSession, pin: String?) = launch {
        _error.value = null
        val credential = if (pin.isNullOrBlank()) JoinCredential.Open else JoinCredential.Pin(pin)
        controller.join(session.advert.sessionId, credential).onFailure { _error.value = it.message }
    }

    fun joinWithInvite(invite: QrInvite) = launch {
        _error.value = null
        controller.joinWithInvite(invite).onFailure { _error.value = it.message }
    }

    fun dismissEnded() = controller.dismissEnded()

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
