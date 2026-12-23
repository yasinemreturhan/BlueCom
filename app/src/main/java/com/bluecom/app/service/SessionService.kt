package com.bluecom.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bluecom.app.MainActivity
import com.bluecom.app.R
import com.bluecom.app.session.SessionController
import com.bluecom.session.SessionPhase
import com.bluecom.session.SessionState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps an active session (radio links, playback and, while talking, the microphone) running with
 * the screen off or the app in the background, with a visible notification as Android requires.
 */
@AndroidEntryPoint
class SessionService : Service() {

    @Inject lateinit var controller: SessionController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LEAVE) {
            controller.leave()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            createChannel()
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(controller.state.value), serviceTypes())
            scope.launch {
                controller.state
                    .map { Triple(it.phase, it.settings?.name, it.members.size) to it.floor.holder }
                    .distinctUntilChanged()
                    .collect {
                        val s = controller.state.value
                        if (s.phase == SessionPhase.ENDED || s.phase == SessionPhase.IDLE) {
                            stopSelf()
                        } else {
                            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(s))
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** The microphone type is only claimed when the permission is granted (Android 14 enforces this). */
    private fun serviceTypes(): Int {
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return types
    }

    private fun buildNotification(s: SessionState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val leave = PendingIntent.getService(
            this, 1,
            Intent(this, SessionService::class.java).setAction(ACTION_LEAVE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val speaker = controller.memberName(s.floor.holder)
        val status = when {
            s.phase == SessionPhase.RECONNECTING -> getString(R.string.status_reconnecting)
            speaker != null -> getString(R.string.session_speaking, speaker)
            else -> resources.getQuantityString(R.plurals.session_participants, s.members.size, s.members.size)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(s.settings?.name ?: getString(R.string.app_name))
            .setContentText(status)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .addAction(0, getString(R.string.session_leave), leave)
            .build()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_LEAVE = "com.bluecom.app.LEAVE"
    }
}
