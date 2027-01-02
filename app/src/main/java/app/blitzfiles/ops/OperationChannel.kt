package app.blitzfiles.ops

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.blitzfiles.R

private const val CHANNEL = "operations"

/** The channel of everything said about file operations, made if it isn't yet. It is silent. */
fun operationChannel(context: Context): NotificationManager {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (manager.getNotificationChannel(CHANNEL) == null) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_operations),
                NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            })
    }
    return manager
}

/** A notification on that channel, as all of them look. */
fun operationNotification(context: Context): Notification.Builder {
    operationChannel(context)
    return Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(context.getColor(R.color.accent))
        .setOnlyAlertOnce(true)
}
