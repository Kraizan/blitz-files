package app.blitzfiles.documents

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import app.blitzfiles.core.Perf
import app.blitzfiles.core.scheduleWhenIdle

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
        fun schedule(context: Context, now: Boolean = false) =
            scheduleWhenIdle(context, JOB_ID, ReadJob::class.java, now = now)
    }
}
