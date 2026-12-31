package app.blitzfiles.core

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Asks for [service] to run while the phone charges and nobody is using it: once, or again every
 * [everyMillis]. One that is already waiting is left as it is. [now] drops the conditions, for a
 * test build.
 */
fun scheduleWhenIdle(
    context: Context, id: Int, service: Class<out JobService>, everyMillis: Long = 0,
    now: Boolean = false,
) {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    if (!now && scheduler.getPendingJob(id) != null) return
    val job = JobInfo.Builder(id, ComponentName(context, service))
    if (now) {
        job.setMinimumLatency(0).setOverrideDeadline(0)
    } else {
        job.setRequiresCharging(true).setRequiresDeviceIdle(true).setRequiresBatteryNotLow(true)
        if (everyMillis > 0) job.setPeriodic(everyMillis)
    }
    scheduler.schedule(job.build())
}
