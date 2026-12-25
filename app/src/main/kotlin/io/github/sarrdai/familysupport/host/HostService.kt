package io.github.sarrdai.familysupport.host

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import io.github.sarrdai.familysupport.MainActivity
import io.github.sarrdai.familysupport.Notifications
import io.github.sarrdai.familysupport.R

/** Foreground service that Android requires for capturing the screen while other apps are used. */
class HostService : Service() {
    private var shownConnected = false
    private val updateNotification = {
        val connected = HostController.state == HostState.Connected
        if (connected != shownConnected && HostController.isSharing) {
            shownConnected = connected
            Notifications.update(Notifications.HOST_ID, buildNotification())
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        HostController.listeners += updateNotification
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Notifications.ACTION_STOP) {
            HostController.stopSharing()
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, Notifications.HOST_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0,
        )
        val grant = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_GRANT, Intent::class.java) }
        try {
            if (grant != null) HostController.startSharing(grant) else stopSelf()
        } catch (_: SecurityException) {
            // The system withdrew the permission in the meantime, e.g. because a previous capture ended just now.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        HostController.listeners -= updateNotification
        super.onDestroy()
    }

    private fun buildNotification(): Notification = Notifications.ongoing(
        this, if (shownConnected) R.string.state_connected else R.string.state_waiting, MainActivity::class.java, R.string.stop_sharing,
    )

    companion object {
        private const val EXTRA_GRANT = "grant"

        fun start(context: Context, projectionGrant: Intent) {
            context.startForegroundService(Intent(context, HostService::class.java).putExtra(EXTRA_GRANT, projectionGrant))
        }
    }
}
