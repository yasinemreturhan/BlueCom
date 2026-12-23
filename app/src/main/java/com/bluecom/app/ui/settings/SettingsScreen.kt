package com.bluecom.app.ui.settings

import com.bluecom.app.ui.theme.blueComTopBarColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluecom.app.R
import com.bluecom.app.data.AppSettings
import com.bluecom.app.ui.session.profileLabel
import com.bluecom.app.ui.session.transportLabel
import com.bluecom.audio.NoiseReduction
import com.bluecom.media.AudioProfile
import com.bluecom.transport.TransportKind
import com.bluecom.transport.TransportPreference
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import com.bluecom.app.platform.DeviceCapabilityReport
import com.bluecom.app.platform.Support

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val storedName by viewModel.displayName.collectAsStateWithLifecycle()
    val device by viewModel.device.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val transports by viewModel.transports.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = blueComTopBarColors(),
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            storedName?.let { NameEditor(it, viewModel::saveName) }
            settings?.let { CommunicationCard(it, transports, viewModel) }
            CapabilityCard(device)
            AboutCard()
        }
    }
}

@Composable
private fun CommunicationCard(settings: AppSettings, transports: List<TransportOption>, viewModel: SettingsViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.settings_audio_quality), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_audio_quality_hint), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioProfile.entries.forEach { profile ->
                    FilterChip(
                        selected = settings.audioProfile == profile,
                        onClick = { viewModel.setAudioProfile(profile) },
                        label = { Text(profileLabel(profile)) },
                    )
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.settings_noise), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_noise_hint), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoiseReduction.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.noiseReduction == mode,
                        onClick = { viewModel.setNoiseReduction(mode) },
                        label = {
                            Text(
                                stringResource(
                                    when (mode) {
                                        NoiseReduction.OFF -> R.string.noise_off
                                        NoiseReduction.SYSTEM -> R.string.noise_system
                                        NoiseReduction.STRONG -> R.string.noise_strong
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.settings_transport), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_transport_hint), style = MaterialTheme.typography.bodySmall)
            transports.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = settings.transport == option.preference,
                        enabled = option.available,
                        onClick = { viewModel.setTransport(option.preference) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = settings.transport == option.preference, onClick = null, enabled = option.available)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(option.preference.let { transportPreferenceLabel(it) })
                        option.unavailableReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_relay), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_relay_hint), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.relayEnabled, onCheckedChange = viewModel::setRelayEnabled)
            }
        }
    }
}

@Composable
private fun transportPreferenceLabel(preference: TransportPreference): String = when (preference) {
    TransportPreference.AUTO -> stringResource(R.string.transport_auto)
    TransportPreference.NEARBY -> transportLabel(TransportKind.NEARBY_CONNECTIONS)
    TransportPreference.WIFI_DIRECT -> transportLabel(TransportKind.WIFI_DIRECT)
    TransportPreference.BLE -> transportLabel(TransportKind.BLE)
}

@Composable
private fun NameEditor(storedName: String, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(storedName) }
    var saved by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(storedName) { if (!saved) name = storedName }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(32); saved = false },
            label = { Text(stringResource(R.string.settings_name_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSave(name); saved = true }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { onSave(name); saved = true }, enabled = name.isNotBlank() && name != storedName) {
                Text(stringResource(R.string.settings_save))
            }
            if (saved && name == storedName) {
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.settings_saved), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun CapabilityCard(device: DeviceCapabilityReport) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.settings_capabilities_header), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_capabilities_note), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            InfoRow(stringResource(R.string.cap_android), "${device.release} (API ${device.sdkInt})")
            InfoRow(stringResource(R.string.cap_device), "${device.manufacturer} ${device.model}")
            SupportRow(R.string.cap_play_services, device.playServices)
            SupportRow(R.string.cap_bluetooth, device.bluetooth)
            SupportRow(R.string.cap_bluetooth_enabled, device.bluetoothEnabled)
            SupportRow(R.string.cap_ble, device.ble)
            SupportRow(R.string.cap_ble_multi_adv, device.bleMultipleAdvertisement)
            SupportRow(R.string.cap_le_audio, device.leAudio)
            SupportRow(R.string.cap_le_audio_broadcast_source, device.leAudioBroadcastSource)
            SupportRow(R.string.cap_le_audio_broadcast_assistant, device.leAudioBroadcastAssistant)
            SupportRow(R.string.cap_wifi_direct, device.wifiDirect)
            SupportRow(R.string.cap_wifi_aware, device.wifiAware)
            SupportRow(R.string.cap_wifi_aware_available, device.wifiAwareAvailable)
            SupportRow(R.string.cap_location_enabled, device.locationEnabled)
        }
    }
}

@Composable
private fun SupportRow(label: Int, support: Support) {
    InfoRow(
        stringResource(label),
        stringResource(
            when (support) {
                Support.YES -> R.string.cap_yes
                Support.NO -> R.string.cap_no
                Support.UNKNOWN -> R.string.cap_unknown
                Support.NOT_APPLICABLE -> R.string.cap_not_applicable
            },
        ),
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun AboutCard() {
    val context = LocalContext.current
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.settings_about_header), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_about_body))
            Text(stringResource(R.string.settings_version, version), style = MaterialTheme.typography.bodySmall)
        }
    }
}
