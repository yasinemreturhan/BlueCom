package com.bluecom.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluecom.app.data.AppSettings
import com.bluecom.app.data.UserPreferencesRepository
import com.bluecom.app.platform.DeviceCapabilities
import com.bluecom.app.platform.DeviceCapabilityReport
import com.bluecom.audio.NoiseReduction
import com.bluecom.media.AudioProfile
import com.bluecom.transport.SwitchableTransport
import com.bluecom.transport.TransportKind
import com.bluecom.transport.TransportPreference
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TransportOption(val preference: TransportPreference, val available: Boolean, val unavailableReason: String?)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferences: UserPreferencesRepository,
    private val capabilities: DeviceCapabilities,
    private val transport: SwitchableTransport,
) : ViewModel() {

    val displayName: StateFlow<String?> = preferences.displayName
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val settings: StateFlow<AppSettings?> = preferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _device = MutableStateFlow(capabilities.report())
    val device: StateFlow<DeviceCapabilityReport> = _device.asStateFlow()

    private val _transports = MutableStateFlow(transportOptions())
    val transports: StateFlow<List<TransportOption>> = _transports.asStateFlow()

    init {
        // Makes sure a node id (and with it the default name) exists before the first edit.
        viewModelScope.launch { preferences.identity() }
    }

    fun refresh() {
        _device.value = capabilities.report()
        _transports.value = transportOptions()
    }

    fun saveName(name: String) = launch { preferences.setDisplayName(name) }
    fun setAudioProfile(profile: AudioProfile) = launch { preferences.setAudioProfile(profile) }
    fun setTransport(preference: TransportPreference) = launch { preferences.setTransport(preference) }
    fun setRelayEnabled(enabled: Boolean) = launch { preferences.setRelayEnabled(enabled) }
    fun setNoiseReduction(mode: NoiseReduction) = launch { preferences.setNoiseReduction(mode) }

    private fun transportOptions(): List<TransportOption> = TransportPreference.entries.map { preference ->
        val kind = when (preference) {
            TransportPreference.AUTO -> null
            TransportPreference.NEARBY -> TransportKind.NEARBY_CONNECTIONS
            TransportPreference.WIFI_DIRECT -> TransportKind.WIFI_DIRECT
            TransportPreference.BLE -> TransportKind.BLE
        }
        val caps = kind?.let { transport.capabilitiesOf(it) }
        TransportOption(preference, available = kind == null || caps?.available == true, unavailableReason = caps?.unavailableReason)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
