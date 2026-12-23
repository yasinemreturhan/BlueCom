package com.bluecom.app.ui.nearby

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluecom.app.platform.DeviceCapabilities
import com.bluecom.app.platform.DeviceCapabilityReport
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.ConnectionState
import com.bluecom.transport.PeerId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NearbyViewModel @Inject constructor(
    private val manager: ConnectionManager,
    private val capabilities: DeviceCapabilities,
) : ViewModel() {

    val state: StateFlow<ConnectionState> = manager.state

    private val _device = MutableStateFlow(capabilities.report())
    val device: StateFlow<DeviceCapabilityReport> = _device.asStateFlow()

    /** Radios and Play services can change while the app is in the background. */
    fun refresh() {
        _device.value = capabilities.report()
        manager.refreshCapabilities()
    }

    fun toggleAdvertising() = launch {
        if (state.value.advertising) manager.stopAdvertising() else manager.startAdvertising()
    }

    fun toggleDiscovery() = launch {
        if (state.value.discovering) manager.stopDiscovery() else manager.startDiscovery()
    }

    fun connect(peer: PeerId) = launch { manager.connect(peer) }
    fun accept(peer: PeerId) = launch { manager.accept(peer) }
    fun reject(peer: PeerId) = launch { manager.reject(peer) }
    fun ping(peer: PeerId) = launch { manager.ping(peer) }
    fun disconnect(peer: PeerId) = launch { manager.disconnect(peer) }
    fun stopAll() = launch { manager.stopAll() }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
