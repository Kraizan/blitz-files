package app.blitzfiles

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.external.Modes
import app.blitzfiles.ops.Finished
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Operations
import app.blitzfiles.ops.Running
import app.blitzfiles.ops.Screen
import app.blitzfiles.ops.Stop
import app.blitzfiles.ops.announces
import app.blitzfiles.ops.notice
import app.blitzfiles.ops.operationChannel
import app.blitzfiles.ops.operationNotification
import app.blitzfiles.ops.report
import app.blitzfiles.ops.stopping

private const val ONGOING = 1
private const val STOPPED = 2
private const val ACTION_CANCEL = "app.blitzfiles.CANCEL"
/** Android drops notifications that change too often. */
private const val UPDATE_MS = 500L

/**
 * Keeps the process alive while a long operation runs, with a notification that shows how far it
 * is and can cancel it. It holds no work of its own: [Operations] does that. No file names appear,
 * since the notification can be read on the lock screen.
 */
class OpService : Service() {
    private var shownAt = 0L
    private var shownCancelled = false
    /** The operation this is in the foreground for. */
    private var shown: Running? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val running = Operations.running
        if (intent?.action == ACTION_CANCEL) {
            running?.cancel?.set(true)
            Operations.onProgress?.invoke()
            if (running == null) stopSelf(startId) else update(true)
            return START_NOT_STICKY
        }
        // Required of every start, even one whose operation has already finished.
        try {
            startForeground(ONGOING, ongoing(running), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            running?.let { stop(it, Stop.REFUSED) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (running == null) {
            finish()
        } else {
            shown = running
            Operations.onServiceUpdate = { update(false) }
        }
        return START_NOT_STICKY
    }

    private fun update(now: Boolean) {
        val running = Operations.running
        if (running == null || running !== shown) {
            // Ended; a following operation asks for the service itself.
            shown?.let { if (it.stop != null) sayStopped() }
            finish()
            return
        }
        val time = SystemClock.elapsedRealtime()
        // A cancellation is said at once.
        val cancelled = running.cancel.get()
        if (!now && cancelled == shownCancelled && time - shownAt < UPDATE_MS) return
        shownAt = time
        shownCancelled = cancelled
        notifications().notify(ONGOING, ongoing(running))
    }

    private fun finish() {
        shown = null
        Operations.onServiceUpdate = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15 and later: a dataSync service has used up its time. It must stop at once. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Operations.running?.let { stop(it, Stop.TIME_LIMIT) }
        sayStopped()
        finish()
    }

    private fun notifications() = operationChannel(this)

    private fun builder(): Notification.Builder {
        notifications()
        return openingBuilder(this)
    }

    private fun ongoing(running: Running?): Notification {
        val builder = builder().setOngoing(true)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (running == null) return builder.build()
        if (running.cancel.get()) {
            return builder.setContentTitle(getString(running.plan.kind.doing))
                .setContentText(getString(running.stopping))
                .setStyle(Notification.BigTextStyle().bigText(getString(running.stopping)))
                .setProgress(0, 0, true)
                .build()
        }
        builder.setContentTitle(getString(running.plan.kind.doing))
        val at = running.progress
        if (at == null || at.filesTotal <= 0) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setContentText(getString(R.string.files_of,
                at.filesDone.toInt(), at.filesTotal.toInt()))
            val part = if (at.bytesTotal > 0) at.bytesDone.toDouble() / at.bytesTotal
                else at.filesDone.toDouble() / at.filesTotal
            builder.setProgress(1000, (part * 1000).toInt(), false)
        }
        val cancel = PendingIntent.getService(this, 0,
            Intent(this, OpService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE)
        builder.addAction(Notification.Action.Builder(
            null, getString(R.string.cancel), cancel).build())
        return builder.build()
    }

    /** Shown only if notifications are allowed; the app says the same when opened. */
    private fun sayStopped() {
        notifications().notify(STOPPED, builder()
            .setContentTitle(getString(R.string.stopped_title))
            .setContentText(getString(R.string.stopped_text))
            .setAutoCancel(true)
            .build())
    }

    companion object {
        /** Cancels through the library, which keeps every source, and remembers why. */
        private fun stop(running: Running, why: Stop) {
            running.stop = why
            running.cancel.set(true)
            Operations.onProgress?.invoke()
        }

        /**
         * Asks for the service, once for each operation. Only while the app is visible: Android
         * refuses otherwise, and then the operation is cancelled.
         */
        fun begin(context: Context, running: Running) {
            // The service lives in Blitz's own process and knows nothing of this one's work.
            if (Modes.active) return
            val kind = running.plan.kind
            // A single rename or new folder is never long.
            if (running.inService || kind == OpKind.RENAME || kind == OpKind.NEW_FOLDER) return
            running.inService = true
            try {
                context.startForegroundService(Intent(context, OpService::class.java))
            } catch (e: RuntimeException) {
                stop(running, Stop.REFUSED)
            }
        }
    }
}

/** For notices that open Blitz when tapped. */
private fun openingBuilder(context: Context) = operationNotification(context)
    .setContentIntent(PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE))

/**
 * Says how a long operation ended, if Blitz isn't on screen to say it. Shown only if
 * notifications are allowed. Main thread.
 */
fun announce(context: Context, done: Finished, long: Boolean) {
    val report = context.resources.report(done)
    val byUser = report.stopped && done.stop == null
    if (!announces(done.plan.kind, long, Screen.shown, byUser)) return
    val folder = done.plan.dest?.let {
        if (it.contentEquals(storageRootPath().toByteArray())) {
            context.getString(R.string.internal_storage)
        } else {
            Volumes.at(it)?.label ?: String(nameIn(it), Charsets.UTF_8)
        }
    }
    val notice = context.resources.notice(done, report, folder)
    // Kept for when Blitz is opened after Android has ended the process.
    Operations.keep(context, report)
    // The folder's name is not for the lock screen.
    val public = openingBuilder(context).setContentTitle(notice.publicTitle).build()
    val builder = openingBuilder(context)
        .setContentTitle(notice.title)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(public)
        .setAutoCancel(true)
    notice.text?.let { builder.setContentText(it).setStyle(Notification.BigTextStyle().bigText(it)) }
    operationChannel(context).notify(STOPPED, builder.build())
}

/** Blitz is open, and says it itself. */
fun clearNotice(context: Context) =
    context.getSystemService(NotificationManager::class.java).cancel(STOPPED)

/** What the operation is doing, as a title. */
val OpKind.doing: Int
    get() = when (this) {
        OpKind.COPY -> R.string.copying
        OpKind.MOVE -> R.string.moving
        OpKind.TRASH -> R.string.trashing
        OpKind.RESTORE -> R.string.restoring
        OpKind.DELETE -> R.string.deleting
        OpKind.RENAME -> R.string.renaming
        OpKind.NEW_FOLDER -> R.string.creating
        OpKind.EXTRACT -> R.string.extracting
        OpKind.COMPRESS -> R.string.compressing
        OpKind.PUT_BACK -> R.string.putting_back
    }
