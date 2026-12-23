package com.bluecom.app.ui.lobby

import com.bluecom.app.ui.theme.blueComTopBarColors
import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluecom.app.R
import com.bluecom.app.platform.NearbyPermissions
import com.bluecom.app.ui.common.PermissionCard
import com.bluecom.app.ui.common.rememberMissingPermissions
import com.bluecom.app.ui.session.noticeText
import com.bluecom.app.ui.session.transportLabel
import com.bluecom.session.DiscoveredSession
import com.bluecom.session.SessionMode
import com.bluecom.session.SessionPhase

/** Create or join a Walkie-Talkie group / Tour Guide session. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LobbyScreen(
    onBack: () -> Unit,
    onScanQr: () -> Unit,
    onActive: () -> Unit,
    viewModel: LobbyViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val transport by viewModel.transport.collectAsStateWithLifecycle()
    val defaultName by viewModel.defaultName.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val walkie = viewModel.mode == SessionMode.WALKIE_TALKIE

    val required = remember {
        NearbyPermissions.required() + Manifest.permission.RECORD_AUDIO +
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())
    }
    val (missing, refresh) = rememberMissingPermissions(required)
    // Microphone and notifications are optional for listeners; radio permissions are not.
    val missingRadio = missing.filter { it in NearbyPermissions.required() }

    LaunchedEffect(session.phase) {
        if (session.phase == SessionPhase.ACTIVE) onActive()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (missingRadio.isEmpty()) viewModel.startBrowsing() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.stopBrowsing() }
    LaunchedEffect(missingRadio.isEmpty()) { if (missingRadio.isEmpty()) viewModel.startBrowsing() }

    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { viewModel.notices.collect { snackbar.showSnackbar(noticeText(context, it)) } }

    var pinTarget by remember { mutableStateOf<DiscoveredSession?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = blueComTopBarColors(),
                title = { Text(stringResource(if (walkie) R.string.home_walkie_title else R.string.home_tour_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (missing.isNotEmpty()) {
                item {
                    PermissionCard(
                        missing = missing,
                        title = stringResource(R.string.perm_title),
                        body = stringResource(R.string.perm_session_body),
                        extra = if (NearbyPermissions.needsLocation) stringResource(R.string.perm_body_location) else null,
                        onResult = refresh,
                    )
                }
            }
            if (missingRadio.isNotEmpty()) return@LazyColumn

            item {
                Text(
                    transport?.let { stringResource(R.string.lobby_using_transport, transportLabel(it)) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (session.phase == SessionPhase.JOINING) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.status_connecting))
                    }
                }
            }
            if (session.phase == SessionPhase.ENDED && session.error != null) {
                item {
                    Text(stringResource(R.string.lobby_join_failed, session.error!!), color = MaterialTheme.colorScheme.error)
                }
            }
            item { CreateCard(walkie, defaultName, session.phase != SessionPhase.JOINING) { name, pin -> viewModel.create(name, pin) } }
            item {
                OutlinedButton(onClick = onScanQr, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.lobby_scan_qr))
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lobby_nearby_header), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
            }
            if (sessions.isEmpty()) {
                item { Text(stringResource(if (walkie) R.string.lobby_none_walkie else R.string.lobby_none_tour)) }
            }
            items(sessions, key = { it.advert.sessionId }) { found ->
                SessionRow(found, enabled = session.phase != SessionPhase.JOINING) {
                    if (found.advert.pinProtected) pinTarget = found else viewModel.join(found, null)
                }
            }
        }
    }

    pinTarget?.let { target ->
        PinDialog(target.advert.sessionName, onDismiss = { pinTarget = null }) { pin ->
            pinTarget = null
            viewModel.join(target, pin)
        }
    }
}

@Composable
private fun CreateCard(walkie: Boolean, defaultName: String, enabled: Boolean, onCreate: (String, String?) -> Unit) {
    var name by rememberSaveable(defaultName) { mutableStateOf(defaultName) }
    var pin by rememberSaveable { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (walkie) R.string.lobby_create_walkie else R.string.lobby_create_tour),
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(32) },
                label = { Text(stringResource(R.string.lobby_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pin,
                onValueChange = { v -> pin = v.filter(Char::isDigit).take(8) },
                label = { Text(stringResource(R.string.lobby_pin_label)) },
                supportingText = { Text(stringResource(R.string.lobby_pin_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { onCreate(name, pin) }, enabled = enabled && name.isNotBlank() && (pin.isEmpty() || pin.length >= 4)) {
                Text(stringResource(if (walkie) R.string.lobby_create_walkie_button else R.string.lobby_create_tour_button))
            }
        }
    }
}

@Composable
private fun SessionRow(found: DiscoveredSession, enabled: Boolean, onJoin: () -> Unit) {
    val advert = found.advert
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        com.bluecom.app.ui.common.Avatar(name = advert.sessionName, size = 48.dp)
        Spacer(Modifier.width(14.dp))
        run {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(advert.sessionName, style = MaterialTheme.typography.titleMedium)
                    if (advert.pinProtected) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.lobby_pin_protected), modifier = Modifier.size(16.dp))
                    }
                }
                Text(stringResource(R.string.lobby_hosted_by, advert.hostName), style = MaterialTheme.typography.bodySmall)
                if (advert.depth > 0) Text(stringResource(R.string.lobby_via_relay), style = MaterialTheme.typography.bodySmall)
                if (advert.locked) Text(stringResource(R.string.lobby_locked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(onClick = onJoin, enabled = enabled && !advert.locked) { Text(stringResource(R.string.lobby_join)) }
        }
    }
}

@Composable
private fun PinDialog(sessionName: String, onDismiss: () -> Unit, onPin: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(sessionName) },
        text = {
            OutlinedTextField(
                value = pin,
                onValueChange = { v -> pin = v.filter(Char::isDigit).take(8) },
                label = { Text(stringResource(R.string.lobby_enter_pin)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
            )
        },
        confirmButton = { TextButton(onClick = { onPin(pin) }, enabled = pin.length >= 4) { Text(stringResource(R.string.lobby_join)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
