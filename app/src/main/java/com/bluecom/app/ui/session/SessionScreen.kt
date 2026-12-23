package com.bluecom.app.ui.session

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.bluecom.app.ui.common.Avatar
import com.bluecom.app.ui.common.avatarColor
import com.bluecom.app.ui.theme.BlueComColors
import com.bluecom.app.ui.theme.CallTheme
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluecom.app.R
import com.bluecom.app.session.Notice
import com.bluecom.app.ui.common.PermissionCard
import com.bluecom.app.ui.common.rememberMissingPermissions
import com.bluecom.app.ui.qr.QrImage
import com.bluecom.audio.AudioRoute
import com.bluecom.audio.RouteType
import com.bluecom.audio.SourceStats
import com.bluecom.media.AudioProfile
import com.bluecom.session.DenyReason
import com.bluecom.session.EndReason
import com.bluecom.session.Member
import com.bluecom.session.Role
import com.bluecom.session.SessionMode
import com.bluecom.session.SessionPhase
import com.bluecom.session.SessionState
import com.bluecom.transport.ConnectionState
import com.bluecom.transport.TransportKind
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(onExit: () -> Unit, viewModel: SessionViewModel = hiltViewModel()) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val links by viewModel.links.collectAsStateWithLifecycle()
    val talkRequested by viewModel.talkRequested.collectAsStateWithLifecycle()
    val audio by viewModel.audio.collectAsStateWithLifecycle()
    val routes by viewModel.routes.collectAsStateWithLifecycle()
    val selectedRoute by viewModel.selectedRoute.collectAsStateWithLifecycle()
    val stats by viewModel.sourceStats.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showQr by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var speakerMuted by remember { mutableStateOf(viewModel.speakerMuted) }
    val (missingMic, refreshMic) = rememberMissingPermissions(listOf(Manifest.permission.RECORD_AUDIO))

    // The call screen is dark in both themes, so the system bars need light icons while it is shown.
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        val transparent = android.graphics.Color.TRANSPARENT
        activity?.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(transparent),
            navigationBarStyle = SystemBarStyle.dark(transparent),
        )
        onDispose { activity?.enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(transparent)) }
    }

    LaunchedEffect(Unit) { viewModel.notices.collect { snackbar.showSnackbar(noticeText(context, it)) } }
    LaunchedEffect(s.phase) { if (s.phase == SessionPhase.IDLE) onExit() }

    val settings = s.settings
    val tour = settings?.mode == SessionMode.TOUR_GUIDE
    val ended = s.phase == SessionPhase.ENDED

    CallTheme {
        Scaffold(
            containerColor = BlueComColors.CallBackground,
            contentColor = MaterialTheme.colorScheme.onSurface,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onExit) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.back)) }
                    },
                    title = {
                        Column {
                            Text(settings?.name ?: stringResource(R.string.app_name), fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(
                                stringResource(if (tour) R.string.home_tour_title else R.string.home_walkie_title) +
                                    " · " + pluralString(context, R.plurals.session_participants, s.members.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        if (s.isHost && !ended) {
                            IconButton(onClick = { showQr = true }) { Icon(Icons.Filled.QrCode2, stringResource(R.string.session_show_qr)) }
                        }
                    },
                )
            },
            bottomBar = {
                if (!ended) {
                    CallBar(
                        s = s,
                        tour = tour,
                        talkRequested = talkRequested,
                        micGranted = missingMic.isEmpty(),
                        speakerMuted = speakerMuted,
                        onToggleSpeaker = {
                            speakerMuted = !speakerMuted
                            viewModel.speakerMuted = speakerMuted
                        },
                        onTalk = viewModel::talk,
                        onPriority = viewModel::priorityTalk,
                        onRequestSpeak = viewModel::requestToSpeak,
                        onEnd = { confirmLeave = true },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            if (ended) {
                EndedCard(s.endReason, Modifier.padding(padding)) {
                    viewModel.dismissEnded()
                    onExit()
                }
                return@Scaffold
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { CallHeader(s, tour, links, audio.micLevel, audio.transmitting) }
                if (missingMic.isNotEmpty()) {
                    item {
                        PermissionCard(
                            missingMic,
                            stringResource(R.string.perm_title),
                            stringResource(R.string.perm_mic_body),
                            refreshMic,
                        )
                    }
                }
                item {
                    Text(
                        pluralString(context, R.plurals.session_participants, s.members.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(s.members, key = { it.nodeId }) { member ->
                    MemberRow(member, s, tour, links, viewModel)
                }
                item {
                    ListenCard(
                        initialVolume = viewModel.volume,
                        muted = speakerMuted,
                        routes = routes,
                        selected = selectedRoute,
                        onVolume = { viewModel.volume = it },
                        onMuted = {
                            speakerMuted = it
                            viewModel.speakerMuted = it
                        },
                        onRoute = viewModel::selectRoute,
                    )
                }
                if (s.isHost) {
                    item { HostCard(s, tour, viewModel) }
                }
                item { StatsCard(stats, s, audio.outputLatencyMs, audio.effects) }
            }
        }

        if (showQr) {
            viewModel.inviteText()?.let { QrDialog(it, s) { showQr = false } }
        }
        if (confirmLeave) {
            AlertDialog(
                onDismissRequest = { confirmLeave = false },
                title = { Text(stringResource(if (s.isHost) R.string.session_close_confirm_title else R.string.session_leave_confirm_title)) },
                text = { Text(stringResource(if (s.isHost) R.string.session_close_confirm_body else R.string.session_leave_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmLeave = false
                        viewModel.leave()
                    }) { Text(stringResource(if (s.isHost) R.string.session_close else R.string.session_leave)) }
                },
                dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

/** Big avatar of whoever holds the channel, like the active speaker tile of a group call. */
@Composable
private fun CallHeader(s: SessionState, tour: Boolean, links: ConnectionState, micLevel: Float, transmitting: Boolean) {
    val holder = s.members.firstOrNull { it.nodeId == s.floor.holder }
    val problem = s.phase == SessionPhase.RECONNECTING || !s.hostReachable
    val status = when {
        s.phase == SessionPhase.RECONNECTING -> stringResource(R.string.status_reconnecting)
        !s.hostReachable -> stringResource(R.string.status_host_unreachable)
        s.floor.holder == s.myNodeId -> stringResource(R.string.status_broadcasting)
        s.floor.holder != null -> stringResource(R.string.status_listening)
        else -> stringResource(R.string.status_connected)
    }
    val details = buildList {
        add(stringResource(R.string.session_role, roleLabel(s.myRole)))
        links.transport?.let { add(stringResource(R.string.lobby_using_transport, transportLabel(it.kind))) }
    }.joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Avatar(
            name = holder?.name ?: s.settings?.name.orEmpty(),
            size = 120.dp,
            icon = if (holder == null) (if (tour) Icons.Filled.Groups else Icons.Filled.Mic) else null,
            speaking = holder != null,
            color = if (holder == null) Color(0xFF2A3942) else avatarColor(holder.name),
            modifier = Modifier.padding(16.dp),
        )
        Text(
            when {
                holder == null -> stringResource(R.string.session_channel_free)
                holder.nodeId == s.myNodeId -> stringResource(R.string.session_you_are_speaking)
                else -> stringResource(R.string.session_speaking, holder.name)
            },
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Text(
            status,
            style = MaterialTheme.typography.titleSmall,
            color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (s.depth > 0) {
            Text(stringResource(R.string.session_depth, s.depth), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (s.relayChildren > 0 && !s.isHost) {
            Text(stringResource(R.string.session_relaying, s.relayChildren), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (transmitting) {
            LinearProgressIndicator(progress = { micLevel.coerceIn(0f, 1f) }, modifier = Modifier.width(200.dp))
        }
    }
}

/** Rounded control bar at the bottom, like the in-call controls of a messenger. */
@Composable
private fun CallBar(
    s: SessionState,
    tour: Boolean,
    talkRequested: Boolean,
    micGranted: Boolean,
    speakerMuted: Boolean,
    onToggleSpeaker: () -> Unit,
    onTalk: (Boolean) -> Unit,
    onPriority: () -> Unit,
    onRequestSpeak: () -> Unit,
    onEnd: () -> Unit,
) {
    Surface(
        color = BlueComColors.CallBar,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilledIconButton(
                onClick = onToggleSpeaker,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (speakerMuted) Color.White else Color(0xFF2A3942),
                    contentColor = if (speakerMuted) BlueComColors.CallBar else Color.White,
                ),
            ) {
                Icon(
                    if (speakerMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = stringResource(if (speakerMuted) R.string.session_unmute_speaker else R.string.session_mute_speaker),
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TalkControl(s, tour, talkRequested, micGranted, onTalk, onPriority, onRequestSpeak)
            }
            FilledIconButton(
                onClick = onEnd,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = BlueComColors.Danger, contentColor = Color.White),
            ) {
                Icon(Icons.Filled.CallEnd, contentDescription = stringResource(if (s.isHost) R.string.session_close else R.string.session_leave))
            }
        }
    }
}

@Composable
private fun TalkControl(
    s: SessionState,
    tour: Boolean,
    talkRequested: Boolean,
    micGranted: Boolean,
    onTalk: (Boolean) -> Unit,
    onPriority: () -> Unit,
    onRequestSpeak: () -> Unit,
) {
    val me = s.me
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            me == null -> Unit
            me.muted -> {
                Icon(Icons.Filled.MicOff, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(
                    stringResource(R.string.session_you_are_muted),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
            me.role == Role.LISTENER -> {
                Text(
                    stringResource(R.string.session_listener_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (s.settings?.allowSpeakRequests == true) {
                    FilledTonalButton(onClick = onRequestSpeak) { Text(stringResource(R.string.session_request_speak)) }
                }
            }
            tour && me.role == Role.HOST -> {
                val on = talkRequested || s.iHoldFloor
                FilledIconButton(
                    onClick = { onTalk(!on) },
                    enabled = micGranted,
                    modifier = Modifier.size(80.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (on) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(if (on) Icons.Filled.MicOff else Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(36.dp))
                }
                Text(
                    stringResource(if (on) R.string.session_stop_broadcast else R.string.session_start_broadcast),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            else -> {
                PushToTalkButton(active = s.iHoldFloor, waiting = talkRequested && !s.iHoldFloor, enabled = micGranted, onTalk = onTalk)
                val someoneElse = s.floor.holder != null && !s.iHoldFloor
                if (someoneElse && me.role.canPreempt) {
                    TextButton(onClick = onPriority) { Text(stringResource(R.string.session_priority_talk)) }
                }
            }
        }
    }
}

/** Hold to talk. For accessibility services a tap toggles instead of requiring a hold. */
@Composable
private fun PushToTalkButton(active: Boolean, waiting: Boolean, enabled: Boolean, onTalk: (Boolean) -> Unit) {
    val latest by rememberUpdatedState(onTalk)
    var latched by remember { mutableStateOf(false) }
    val label = stringResource(R.string.session_ptt)
    val stateText = stringResource(
        when {
            active -> R.string.status_broadcasting
            waiting -> R.string.session_waiting_floor
            else -> R.string.session_ptt_hint
        },
    )
    val color = when {
        active -> MaterialTheme.colorScheme.error
        waiting -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .drawBehind { if (active) drawCircle(color.copy(alpha = 0.28f), radius = size.minDimension / 2f * 1.22f) }
                .clip(CircleShape)
                .background(if (enabled) color else color.copy(alpha = 0.35f))
                .semantics {
                    role = SemanticsRole.Button
                    contentDescription = label
                    stateDescription = stateText
                    if (enabled) {
                        onClick(label) {
                            latched = !latched
                            latest(latched)
                            true
                        }
                    }
                }
                .then(
                    if (enabled) {
                        Modifier.pointerInput(Unit) {
                            detectTapGestures(onPress = {
                                latest(true)
                                tryAwaitRelease()
                                latest(false)
                            })
                        }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Mic, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
        }
        Text(stateText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ListenCard(
    initialVolume: Float,
    muted: Boolean,
    routes: List<AudioRoute>,
    selected: AudioRoute?,
    onVolume: (Float) -> Unit,
    onMuted: (Boolean) -> Unit,
    onRoute: (AudioRoute) -> Unit,
) {
    var volume by remember { mutableFloatStateOf(initialVolume) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onMuted(!muted) }) {
                    Icon(
                        if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(if (muted) R.string.session_unmute_speaker else R.string.session_mute_speaker),
                    )
                }
                Slider(
                    value = volume,
                    onValueChange = { volume = it; onVolume(it) },
                    valueRange = 0f..2f,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "volume" },
                )
            }
            if (routes.isNotEmpty()) {
                Text(stringResource(R.string.session_output), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    routes.forEach { route ->
                        FilterChip(
                            selected = route.id == selected?.id,
                            onClick = { onRoute(route) },
                            label = { Text(routeLabel(route)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HostCard(s: SessionState, tour: Boolean, viewModel: SessionViewModel) {
    val settings = s.settings ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.session_host_controls), style = MaterialTheme.typography.titleMedium)
            SwitchRow(stringResource(R.string.session_lock), settings.locked) { viewModel.setLocked(it) }
            if (tour) {
                SwitchRow(stringResource(R.string.session_allow_requests), settings.allowSpeakRequests) { viewModel.setAllowSpeakRequests(it) }
            }
            Text(stringResource(R.string.settings_audio_quality), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioProfile.entries.forEach { profile ->
                    FilterChip(selected = settings.profile == profile, onClick = { viewModel.setProfile(profile) }, label = { Text(profileLabel(profile)) })
                }
            }
            if (s.speakRequests.isNotEmpty()) {
                HorizontalDivider()
                Text(stringResource(R.string.session_speak_requests), style = MaterialTheme.typography.labelLarge)
                s.speakRequests.forEach { id ->
                    val name = s.members.firstOrNull { it.nodeId == id }?.name ?: id.toString()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f))
                        TextButton(onClick = { viewModel.setRole(id, Role.SPEAKER) }) { Text(stringResource(R.string.session_allow)) }
                        TextButton(onClick = { viewModel.dismissRequest(id) }) { Text(stringResource(R.string.session_dismiss)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun MemberRow(member: Member, s: SessionState, tour: Boolean, links: ConnectionState, viewModel: SessionViewModel) {
    var menu by remember { mutableStateOf(false) }
    val direct = links.connected.firstOrNull { it.nodeId == member.nodeId }
    val isMe = member.nodeId == s.myNodeId
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(name = member.name, size = 44.dp, speaking = member.nodeId == s.floor.holder)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (isMe) stringResource(R.string.session_member_you, member.name) else member.name, style = MaterialTheme.typography.titleMedium)
                    if (member.muted) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.MicOff, stringResource(R.string.session_muted), Modifier.size(16.dp))
                    }
                    if (member.nodeId == s.floor.holder) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.Mic, stringResource(R.string.status_broadcasting), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
                Text(roleLabel(member.role), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Only measured values: RTT exists only for phones we are directly linked to.
                direct?.lastRttMs?.let { Text(stringResource(R.string.nearby_rtt, it), style = MaterialTheme.typography.bodySmall) }
                if (direct == null && !isMe && member.depth > 0) {
                    Text(stringResource(R.string.session_via_relay_depth, member.depth), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (s.isHost && !isMe) {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.session_member_actions)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (member.muted) R.string.session_unmute else R.string.session_mute)) },
                            onClick = { menu = false; viewModel.setMuted(member.nodeId, !member.muted) },
                        )
                        if (tour) {
                            val toSpeaker = member.role == Role.LISTENER
                            DropdownMenuItem(
                                text = { Text(stringResource(if (toSpeaker) R.string.session_make_speaker else R.string.session_make_listener)) },
                                onClick = { menu = false; viewModel.setRole(member.nodeId, if (toSpeaker) Role.SPEAKER else Role.LISTENER) },
                            )
                        } else {
                            val toAdmin = member.role != Role.ADMIN
                            DropdownMenuItem(
                                text = { Text(stringResource(if (toAdmin) R.string.session_make_admin else R.string.session_remove_admin)) },
                                onClick = { menu = false; viewModel.setRole(member.nodeId, if (toAdmin) Role.ADMIN else Role.SPEAKER) },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.session_transfer_host)) },
                            onClick = { menu = false; viewModel.transferHost(member.nodeId) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.session_remove), color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; viewModel.remove(member.nodeId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsCard(stats: List<SourceStats>, s: SessionState, outputLatencyMs: Int, effects: com.bluecom.audio.CaptureEffects?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.stats_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.stats_note), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.stats_output_buffer, outputLatencyMs), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            effects?.let {
                Text(
                    stringResource(
                        R.string.stats_effects,
                        onOff(it.echoCanceler),
                        stringResource(
                            when {
                                it.neuralNoiseSuppressor -> R.string.noise_strong
                                it.noiseSuppressor -> R.string.noise_system
                                else -> R.string.noise_off
                            },
                        ),
                        onOff(it.gainControl),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (stats.isEmpty()) Text(stringResource(R.string.stats_none), style = MaterialTheme.typography.bodySmall)
            stats.forEach { st ->
                val name = s.members.firstOrNull { it.nodeId == st.sourceId }?.name ?: st.sourceId.toString()
                val j = st.jitter
                Text(
                    stringResource(
                        R.string.stats_source,
                        name,
                        String.format(Locale.ROOT, "%.1f", j.lossRatio * 100),
                        j.late,
                        j.targetDelayMs,
                        j.bufferedMs,
                        st.networkDelayMs?.toString() ?: "—",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun onOff(on: Boolean) = stringResource(if (on) R.string.cap_yes else R.string.cap_no)

@Composable
private fun EndedCard(reason: EndReason?, modifier: Modifier, onBack: () -> Unit) {
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(
                when (reason) {
                    EndReason.CLOSED_BY_HOST -> R.string.ended_closed
                    EndReason.REMOVED -> R.string.ended_removed
                    EndReason.CONNECTION_LOST -> R.string.ended_connection_lost
                    EndReason.JOIN_FAILED -> R.string.ended_join_failed
                    EndReason.LEFT, null -> R.string.ended_left
                },
            ),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onBack) { Text(stringResource(R.string.back)) }
    }
}

@Composable
private fun QrDialog(invite: String, s: SessionState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.settings?.name.orEmpty()) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QrImage(invite, 240.dp, stringResource(R.string.session_show_qr))
                Text(stringResource(R.string.session_qr_hint), textAlign = TextAlign.Center)
                s.sessionId?.let {
                    Text(
                        stringResource(R.string.session_code, it.toULong().toString(16).takeLast(8).uppercase(Locale.ROOT)),
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (s.settings?.pinProtected == true) Text(stringResource(R.string.session_qr_pin_note), textAlign = TextAlign.Center)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
fun roleLabel(role: Role?): String = stringResource(
    when (role) {
        Role.HOST -> R.string.role_host
        Role.ADMIN -> R.string.role_admin
        Role.SPEAKER -> R.string.role_speaker
        Role.LISTENER -> R.string.role_listener
        null -> R.string.cap_unknown
    },
)

@Composable
fun transportLabel(kind: TransportKind): String = stringResource(
    when (kind) {
        TransportKind.NEARBY_CONNECTIONS -> R.string.transport_nearby
        TransportKind.WIFI_DIRECT -> R.string.transport_wifi_direct
        TransportKind.BLE -> R.string.transport_ble
        TransportKind.BLUETOOTH_CLASSIC -> R.string.transport_bluetooth
        TransportKind.WIFI_AWARE -> R.string.transport_wifi_aware
    },
)

@Composable
fun profileLabel(profile: AudioProfile): String = stringResource(
    when (profile) {
        AudioProfile.LOW_BANDWIDTH -> R.string.profile_low
        AudioProfile.BALANCED -> R.string.profile_balanced
        AudioProfile.HIGH_QUALITY -> R.string.profile_high
    },
)

@Composable
private fun routeLabel(route: AudioRoute): String {
    val base = stringResource(
        when (route.type) {
            RouteType.SPEAKER -> R.string.route_speaker
            RouteType.EARPIECE -> R.string.route_earpiece
            RouteType.WIRED_HEADSET -> R.string.route_wired
            RouteType.BLUETOOTH -> R.string.route_bluetooth
            RouteType.USB -> R.string.route_usb
            RouteType.OTHER -> R.string.route_other
        },
    )
    return if (route.name.isNotBlank() && route.type == RouteType.BLUETOOTH) "$base · ${route.name}" else base
}

private fun pluralString(context: Context, id: Int, count: Int) = context.resources.getQuantityString(id, count, count)

fun noticeText(context: Context, notice: Notice): String = when (notice) {
    is Notice.FloorDenied -> context.getString(
        when (notice.reason) {
            DenyReason.BUSY -> R.string.notice_floor_busy
            DenyReason.MUTED -> R.string.notice_floor_muted
            DenyReason.NOT_ALLOWED -> R.string.notice_floor_not_allowed
        },
    )
    is Notice.JoinFailed -> context.getString(R.string.lobby_join_failed, notice.reason)
    is Notice.AudioProblem -> context.getString(R.string.notice_audio_problem, notice.message)
    Notice.HeadsetUnplugged -> context.getString(R.string.notice_headset_unplugged)
    Notice.AudioFocusLost -> context.getString(R.string.notice_focus_lost)
    Notice.BecameHost -> context.getString(R.string.notice_became_host)
    is Notice.SpeakRequest -> context.getString(R.string.notice_speak_request, notice.name)
}
