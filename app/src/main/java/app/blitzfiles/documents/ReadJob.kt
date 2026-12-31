package app.blitzfiles.documents

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.blitzfiles.core.Perf

private const val JOB_ID = 41
/** A job may run for about ten minutes; it is asked for again if more is left. */
private const val JOB_MS = 8 * 60_000L

/** Reads the bulk of the documents while the phone charges and nobody is using it. */
class ReadJob : JobService() {
    private var run: Indexer.Run? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        val from = Perf.now()
        run = Indexer.start(this, JOB_MS, rescan = true) { left ->
            run = null
            Perf.log("docsJob ms=${Perf.ms(from)} left=$left")
            // Asked for again, later each time, while there is more or it can't be written.
            jobFinished(parameters, left != Indexer.Left.NOTHING)
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        run?.stop()
        run = null
        return true
    }

    companion object {
        /** [now] drops the conditions, for a test build. */
        fun schedule(context: Context, now: Boolean = false) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!now && scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, ReadJob::class.java))
            if (now) {
                job.setMinimumLatency(0).setOverrideDeadline(0)
            } else {
                job.setRequiresCharging(true).setRequiresDeviceIdle(true)
                    .setRequiresBatteryNotLow(true)
            }
            scheduler.schedule(job.build())
        }
    }
}
