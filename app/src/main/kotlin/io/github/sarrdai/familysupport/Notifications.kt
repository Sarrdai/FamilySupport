package io.github.sarrdai.familysupport

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import io.github.sarrdai.familysupport.host.ApprovalActivity

object Notifications {
    const val HOST_ID = 1
    const val SUPPORTER_ID = 2
    const val ACTION_STOP = "stop"
    private const val ALERT_ID = 3
    private const val APPROVAL_ID = 4
    private const val SESSION_CHANNEL = "session"
    private const val ALERT_CHANNEL = "alert"

    private val manager = App.context.getSystemService(NotificationManager::class.java)

    init {
        val context = App.context
        manager.createNotificationChannel(
            NotificationChannel(SESSION_CHANNEL, context.getString(R.string.channel_session), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, context.getString(R.string.channel_alert), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    /** Ongoing notification that opens [activity] and sends [ACTION_STOP] to the service when asked to end. */
    fun ongoing(service: Service, @StringRes text: Int, activity: Class<out Activity>, @StringRes stopText: Int): Notification {
        val open = PendingIntent.getActivity(
            service, 0, Intent(service, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            service, 0, Intent(service, service.javaClass).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(service, SESSION_CHANNEL)
            .setSmallIcon(R.drawable.ic_support)
            .setColor(service.getColor(R.color.primary))
            .setContentTitle(service.getString(R.string.app_name))
            .setContentText(service.getString(text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, service.getString(stopText), stop).build())
            .build()
    }

    fun update(id: Int, notification: Notification) = manager.notify(id, notification)

    /** Shown while another app is in front; tapping it opens the question. */
    fun askApproval(context: Context, code: String) = manager.notify(
        APPROVAL_ID,
        Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_support)
            .setColor(context.getColor(R.color.primary))
            .setContentTitle(context.getString(R.string.approval_notification, code))
            .setContentText(context.getString(R.string.approval_open))
            .setContentIntent(PendingIntent.getActivity(context, 0, ApprovalActivity.intent(context), PendingIntent.FLAG_IMMUTABLE))
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .build(),
    )

    fun cancelApproval() = manager.cancel(APPROVAL_ID)

    /** Heads-up so that nobody can watch the screen unnoticed. */
    fun alertConnected(context: Context) = manager.notify(
        ALERT_ID,
        Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_support)
            .setColor(context.getColor(R.color.primary))
            .setContentTitle(context.getString(R.string.channel_alert))
            .setContentText(context.getString(R.string.alert_connected))
            .setTimeoutAfter(10_000)
            .setAutoCancel(true)
            .build(),
    )
}
