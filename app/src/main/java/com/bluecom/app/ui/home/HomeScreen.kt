package com.bluecom.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluecom.app.R
import com.bluecom.app.data.RecentSession
import com.bluecom.app.ui.common.Avatar
import com.bluecom.app.ui.theme.BlueComColors
import com.bluecom.app.ui.theme.blueComTopBarColors
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    connectedCount: Int,
    activeSessionName: String?,
    recent: List<RecentSession>,
    onOpenWalkie: () -> Unit,
    onOpenTour: () -> Unit,
    onOpenSession: () -> Unit,
    onOpenNearby: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = blueComTopBarColors(),
                title = {
                    Column {
                        Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.app_tagline), style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.home_settings_title))
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = if (activeSessionName != null) onOpenSession else onOpenWalkie,
                containerColor = BlueComColors.Green,
                contentColor = Color.White,
            ) {
                Icon(
                    if (activeSessionName != null) Icons.Filled.Mic else Icons.Filled.GroupAdd,
                    stringResource(R.string.home_walkie_title),
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            if (activeSessionName != null) {
                item { OngoingBanner(activeSessionName, onOpenSession) }
            }
            item {
                ChatRow(
                    icon = Icons.Filled.Mic,
                    title = stringResource(R.string.home_walkie_title),
                    subtitle = stringResource(R.string.home_walkie_body),
                    onClick = onOpenWalkie,
                )
            }
            item {
                ChatRow(
                    icon = Icons.Filled.Groups,
                    title = stringResource(R.string.home_tour_title),
                    subtitle = stringResource(R.string.home_tour_body),
                    onClick = onOpenTour,
                )
            }
            item {
                ChatRow(
                    icon = Icons.Filled.SettingsInputAntenna,
                    title = stringResource(R.string.home_nearby_title),
                    subtitle = if (connectedCount > 0) {
                        pluralStringResource(R.plurals.home_connected_count, connectedCount, connectedCount)
                    } else {
                        stringResource(R.string.home_nearby_body)
                    },
                    onClick = onOpenNearby,
                )
            }
            if (recent.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.home_recent),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
                    )
                }
                items(recent, key = { it.sessionId }) { RecentRow(it) }
            }
        }
    }
}

@Composable
private fun OngoingBanner(name: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BlueComColors.Green)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Mic, contentDescription = null, tint = Color.White)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.home_active_session), color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(name, color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChatRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = title, size = 52.dp, icon = icon, color = BlueComColors.Green)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RecentRow(session: RecentSession) {
    val tour = session.mode == "TOUR_GUIDE"
    val mode = stringResource(if (tour) R.string.home_tour_title else R.string.home_walkie_title)
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(session.lastActiveAt))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = session.name, size = 48.dp, icon = if (tour) Icons.Filled.Groups else null)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(session.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(mode, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
