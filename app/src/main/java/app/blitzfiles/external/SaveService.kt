package app.blitzfiles.external

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import app.blitzfiles.R
import app.blitzfiles.ops.operationNotification

private const val NOTIFICATION = 3
private const val ACTION_CANCEL = "app.blitzfiles.CANCEL_SAVE"

/** Keeps the process, and the right to read what was shared, while a [SaveJob] runs. */
class SaveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            SaveJob.running?.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = this
        // It may have ended before the service started.
        if (SaveJob.running == null) end()
        return START_NOT_STICKY
    }

    /** Android's time limit for work in the background. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        SaveJob.running?.cancel()
        end()
    }

    private fun notification(): Notification {
        val cancel = PendingIntent.getService(this, 0,
            Intent(this, SaveService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE)
        return operationNotification(this)
            .setContentTitle(getString(R.string.saving))
            .setOngoing(true)
            .setProgress(0, 0, true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
            .build()
    }

    companion object {
        private var running: SaveService? = null

        fun begin(context: Context, uris: List<Uri>) {
            val intent = Intent(context, SaveService::class.java)
            val content = uris.filter { it.scheme == "content" }
            if (content.isNotEmpty()) {
                intent.clipData = ClipData.newRawUri(null, content[0]).apply {
                    for (i in 1 until content.size) addItem(ClipData.Item(content[i]))
                }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                try {
                    context.startForegroundService(intent)
                } catch (e: SecurityException) {
                    // Some of them can't be passed on; the activity's own right to read stays.
                    intent.clipData = null
                    intent.flags = 0
                    context.startForegroundService(intent)
                }
            } catch (e: RuntimeException) {
                // Not allowed just now: the copy still runs while Blitz is on screen.
            }
        }

        fun end() {
            running?.let {
                it.stopForeground(STOP_FOREGROUND_REMOVE)
                it.stopSelf()
            }
            running = null
        }
    }
}
