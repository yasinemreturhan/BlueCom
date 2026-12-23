package com.bluecom.app.ui.nearby

import com.bluecom.app.ui.theme.blueComTopBarColors
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluecom.app.R
import com.bluecom.app.platform.DeviceCapabilityReport
import com.bluecom.app.platform.NearbyPermissions
import com.bluecom.app.platform.Support
import com.bluecom.transport.ConnectedPeer
import com.bluecom.transport.ConnectionState
import com.bluecom.transport.DiscoveredPeer
import com.bluecom.transport.PendingConnection
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyScreen(onBack: () -> Unit, viewModel: NearbyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val device by viewModel.device.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var missingPermissions by remember { mutableStateOf(NearbyPermissions.missing(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        missingPermissions = NearbyPermissions.missing(context)
        viewModel.refresh()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = blueComTopBarColors(),
                title = { Text(stringResource(R.string.nearby_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (missingPermissions.isNotEmpty()) {
                item {
                    PermissionCard(missingPermissions) { missingPermissions = NearbyPermissions.missing(context) }
                }
            } else {
                radioWarnings(device)
                item { StatusCard(state, viewModel) }
                pendingSection(state.pending, viewModel)
                connectedSection(state.connected, viewModel)
                discoveredSection(state, viewModel)
                logSection(state)
            }
        }
    }
}

@Composable
private fun PermissionCard(missing: List<String>, onResult: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        onResult()
    }
    // After a denial, Android stops showing the dialog once no rationale is offered; send the user to settings.
    val permanentlyDenied = asked && activity != null &&
        missing.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }

    WarningCard {
        Text(stringResource(R.string.perm_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.perm_body))
        if (NearbyPermissions.needsLocation) Text(stringResource(R.string.perm_body_location))
        if (permanentlyDenied) {
            Button(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            }) { Text(stringResource(R.string.perm_open_settings)) }
        } else {
            Button(onClick = { launcher.launch(missing.toTypedArray()) }) { Text(stringResource(R.string.perm_grant)) }
        }
    }
}

private fun LazyListScope.radioWarnings(device: DeviceCapabilityReport) {
    if (device.bluetoothEnabled == Support.NO) {
        item {
            WarningCard {
                Text(stringResource(R.string.radio_bluetooth_off))
                OpenSettingsButton(Settings.ACTION_BLUETOOTH_SETTINGS)
            }
        }
    }
    if (NearbyPermissions.needsLocation && device.locationEnabled == Support.NO) {
        item {
            WarningCard {
                Text(stringResource(R.string.radio_location_off, device.sdkInt))
                OpenSettingsButton(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            }
        }
    }
}

@Composable
private fun OpenSettingsButton(action: String) {
    val context = LocalContext.current
    TextButton(onClick = { context.startActivity(Intent(action)) }) {
        Text(stringResource(R.string.radio_open_settings))
    }
}

@Composable
private fun StatusCard(state: ConnectionState, viewModel: NearbyViewModel) {
    val transport = state.transport
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.nearby_transport_label), style = MaterialTheme.typography.titleMedium)
            if (transport != null && !transport.available) {
                Text(
                    stringResource(R.string.nearby_transport_unsupported, transport.unavailableReason.orEmpty()),
                    color = MaterialTheme.colorScheme.error,
                )
                return@Column
            }
            Text(statusLabel(state), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.advertising,
                    onClick = viewModel::toggleAdvertising,
                    label = { Text(stringResource(R.string.nearby_advertise)) },
                )
                FilterChip(
                    selected = state.discovering,
                    onClick = viewModel::toggleDiscovery,
                    label = { Text(stringResource(R.string.nearby_discover)) },
                )
                AssistChip(onClick = viewModel::stopAll, label = { Text(stringResource(R.string.nearby_stop_all)) })
            }
        }
    }
}

@Composable
private fun statusLabel(state: ConnectionState): String = stringResource(
    when {
        state.connected.isNotEmpty() -> R.string.nearby_status_connected
        state.pending.isNotEmpty() || state.requesting.isNotEmpty() -> R.string.nearby_status_connecting
        state.linkLostAtMs != null -> R.string.nearby_status_disconnected
        state.discovering -> R.string.nearby_status_searching
        state.advertising -> R.string.nearby_status_visible
        else -> R.string.nearby_status_idle
    },
)

private fun LazyListScope.pendingSection(pending: List<PendingConnection>, viewModel: NearbyViewModel) {
    if (pending.isEmpty()) return
    item { SectionHeader(stringResource(R.string.nearby_pending_header)) }
    items(pending, key = { "pending-${it.peer.value}" }) { request ->
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        if (request.incoming) R.string.nearby_pending_incoming else R.string.nearby_pending_outgoing,
                        request.name,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.nearby_pending_code, request.authDigits),
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                )
                Text(stringResource(R.string.nearby_pending_hint), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { viewModel.accept(request.peer) }) { Text(stringResource(R.string.nearby_accept)) }
                    OutlinedButton(onClick = { viewModel.reject(request.peer) }) { Text(stringResource(R.string.nearby_reject)) }
                }
            }
        }
    }
}

private fun LazyListScope.connectedSection(connected: List<ConnectedPeer>, viewModel: NearbyViewModel) {
    item { SectionHeader(stringResource(R.string.nearby_connected_header)) }
    if (connected.isEmpty()) {
        item { Text(stringResource(R.string.nearby_connected_empty), style = MaterialTheme.typography.bodyMedium) }
        return
    }
    items(connected, key = { "connected-${it.peer.value}" }) { peer ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(peer.displayName ?: peer.endpointName, style = MaterialTheme.typography.titleMedium)
                peer.nodeId?.let {
                    Text(
                        stringResource(R.string.nearby_node_id, it.toULong().toString(16).uppercase(Locale.ROOT)),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Text(
                    peer.lastRttMs?.let { stringResource(R.string.nearby_rtt, it) }
                        ?: stringResource(R.string.nearby_rtt_unknown),
                )
                Text(
                    stringResource(R.string.nearby_ping_stats, peer.pingsSent, peer.pongsReceived),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { viewModel.ping(peer.peer) }) { Text(stringResource(R.string.nearby_ping)) }
                    OutlinedButton(onClick = { viewModel.disconnect(peer.peer) }) {
                        Text(stringResource(R.string.nearby_disconnect))
                    }
                }
            }
        }
    }
}

private fun LazyListScope.discoveredSection(state: ConnectionState, viewModel: NearbyViewModel) {
    val connectedIds = state.connected.map { it.peer }.toSet()
    val pendingIds = state.pending.map { it.peer }.toSet()
    val candidates = state.discovered.filterNot { it.peer in connectedIds }
    item {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(stringResource(R.string.nearby_discovered_header))
            if (state.discovering) CircularProgressIndicator(Modifier.padding(start = 4.dp), strokeWidth = 2.dp)
        }
    }
    if (candidates.isEmpty()) {
        item { Text(stringResource(R.string.nearby_discovered_empty), style = MaterialTheme.typography.bodyMedium) }
        return
    }
    items(candidates, key = { "found-${it.peer.value}" }) { found: DiscoveredPeer ->
        val busy = found.peer in state.requesting || found.peer in pendingIds
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(found.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (busy) {
                    Text(stringResource(R.string.nearby_status_connecting), style = MaterialTheme.typography.labelLarge)
                } else {
                    Button(onClick = { viewModel.connect(found.peer) }) { Text(stringResource(R.string.nearby_connect)) }
                }
            }
        }
    }
}

private fun LazyListScope.logSection(state: ConnectionState) {
    if (state.log.isEmpty()) return
    item { SectionHeader(stringResource(R.string.nearby_log_header)) }
    item {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                state.log.takeLast(LOG_LINES).asReversed().forEach { entry ->
                    Text(
                        "%.1fs  %s".format(Locale.ROOT, entry.atMs / 1000.0, entry.message),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun WarningCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

private const val LOG_LINES = 50
