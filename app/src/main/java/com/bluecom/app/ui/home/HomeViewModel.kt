package com.bluecom.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluecom.app.data.RecentSession
import com.bluecom.app.data.RecentSessionDao
import com.bluecom.session.SessionManager
import com.bluecom.session.SessionPhase
import com.bluecom.transport.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    connections: ConnectionManager,
    session: SessionManager,
    recentSessions: RecentSessionDao,
) : ViewModel() {
    val connectedCount: StateFlow<Int> = connections.state.map { it.connected.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val activeSessionName: StateFlow<String?> = session.state
        .map { s -> s.settings?.name?.takeIf { s.phase == SessionPhase.ACTIVE || s.phase == SessionPhase.RECONNECTING } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val recent: StateFlow<List<RecentSession>> = recentSessions.recent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}
