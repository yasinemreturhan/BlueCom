package com.bluecom.app.ui.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bluecom.app.R

fun Context.missingPermissions(permissions: List<String>): List<String> =
    permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

/** Tracks which of [permissions] are still missing, refreshed whenever the screen resumes. */
@Composable
fun rememberMissingPermissions(permissions: List<String>): Pair<List<String>, () -> Unit> {
    val context = LocalContext.current
    var missing by remember(permissions) { mutableStateOf(context.missingPermissions(permissions)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { missing = context.missingPermissions(permissions) }
    return missing to { missing = context.missingPermissions(permissions) }
}

/** Explains why permissions are needed and requests them; falls back to app settings after a permanent denial. */
@Composable
fun PermissionCard(missing: List<String>, title: String, body: String, onResult: () -> Unit, extra: String? = null) {
    val context = LocalContext.current
    val activity = context as? Activity
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        onResult()
    }
    val permanentlyDenied = asked && activity != null &&
        missing.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body)
            extra?.let { Text(it) }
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
}
