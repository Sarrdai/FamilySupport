package io.github.sarrdai.familysupport.supporter

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.ServiceCompat
import io.github.sarrdai.familysupport.Notifications
import io.github.sarrdai.familysupport.R

/** Keeps the connection alive and shows the restore bubble while the supporter uses other apps. */
class SupporterService : Service() {
    private var bubble: OverlayBubble? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SupporterActivity.onVisibilityChanged = ::updateBubble
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Notifications.ACTION_STOP) {
            SupporterController.end()
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = Notifications.ongoing(
            this, R.string.supporter_running, SupporterActivity::class.java, R.string.disconnect,
        )
        ServiceCompat.startForeground(
            this, Notifications.SUPPORTER_ID, notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (!SupporterController.isActive) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SupporterActivity.onVisibilityChanged = null
        bubble?.remove()
        bubble = null
        super.onDestroy()
    }

    private fun updateBubble() {
        bubble?.remove()
        bubble = if (SupporterActivity.isVisible || !Settings.canDrawOverlays(this)) null else OverlayBubble(this) {
            startActivity(Intent(this, SupporterActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
