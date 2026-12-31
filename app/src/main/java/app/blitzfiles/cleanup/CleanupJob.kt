package app.blitzfiles.cleanup

import android.annotation.SuppressLint
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.Environment
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.scheduleWhenIdle

private const val JOB_ID = 42
/** How often it looks for new photos: at most once a night. */
private const val EVERY_MILLIS = 24L * 60 * 60 * 1000

/**
 * Brings "Free up space" up to date while the phone charges and nobody is using it. It learns of
 * new photos by looking: once a day it surveys storage, and only what it doesn't know is decoded
 * and compared. What it has done when stopped is kept, and the next run goes on from there.
 */
class CleanupJob : JobService() {
    private var scan: CleanupScan? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        if (!Environment.isExternalStorageManager()) return false
        // One that the screen left waiting, off screen, would hold this one up.
        CleanupStore.stop()
        val run = CleanupScan(this, Gate())
        scan = run
        running = run
        val app = applicationContext
        Thread({
            Volumes.start(app)
            run.run(object : CleanupScan.Listener {})
            mainExecutor.execute {
                // Unless the system stopped it, which then asks again itself.
                if (scan === run) {
                    scan = null
                    jobFinished(parameters, false)
                }
            }
        }, "blitz-cleanup-job").start()
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        scan?.stop()
        scan = null
        return true
    }

    companion object {
        // Holds only the application's context.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var running: CleanupScan? = null

        /** The screen is about to look for itself. */
        fun stopRunning() {
            running?.stop()
            running = null
        }

        fun schedule(context: Context) =
            scheduleWhenIdle(context, JOB_ID, CleanupJob::class.java, EVERY_MILLIS)
    }
}
