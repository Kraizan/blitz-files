package app.blitzfiles.documents

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import app.blitzfiles.core.Work

/**
 * How long after a run that left [left] the next slice begins: [cut] says that something cut its
 * slice short. Null if not before the files change or the screen is opened again.
 */
internal fun nextSlice(left: Indexer.Left, cut: Boolean): Long? = when {
    left != Indexer.Left.MORE -> null
    cut -> DocumentLimits.QUIET_MS
    else -> DocumentLimits.REST_MS
}

/**
 * Reads in short slices while Blitz is in front and left alone. Anything the user does stops it at
 * the next page. All on the main thread; a touch that moves costs one comparison.
 */
class IdleReading(private val activity: Activity, private val busy: () -> Boolean) {
    private var run: Indexer.Run? = null
    private var active = false
    /** Nothing is left to do until the files change or the screen is opened again. */
    private var finished = false
    private val slice = Runnable(::startSlice)

    /** In front again, or for the first time, after the first screen has settled. */
    fun resume() {
        active = true
        finished = false
        later(DocumentLimits.QUIET_MS)
    }

    fun pause() {
        active = false
        interrupt()
        Work.main.removeCallbacks(slice)
    }

    /** Files have changed. */
    fun outdated() {
        Indexer.outdated = true
        finished = false
        if (active && run == null) later(DocumentLimits.QUIET_MS)
    }

    fun touched(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                interrupt()
                Work.main.removeCallbacks(slice)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> later(DocumentLimits.QUIET_MS)
        }
    }

    /** A key was typed: the keyboard's touches don't come through the activity. */
    fun typed() {
        interrupt()
        later(DocumentLimits.QUIET_MS)
    }

    private fun interrupt() {
        run?.stop()
    }

    private fun later(ms: Long) {
        if (!active || finished) return
        Work.main.removeCallbacks(slice)
        Work.main.postDelayed(slice, ms)
    }

    private fun startSlice() {
        if (!active || run != null || activity.isDestroyed) return
        if (busy() || !Indexer.powerAllows(activity)) return later(DocumentLimits.QUIET_MS)
        val from = SystemClock.elapsedRealtime()
        var stopped = false
        run = Indexer.start(activity, DocumentLimits.SLICE_MS, rescan = false) { left ->
            run = null
            stopped = SystemClock.elapsedRealtime() - from < DocumentLimits.SLICE_MS
            val wait = nextSlice(left, stopped)
            if (wait == null) finished = true else later(wait)
            // What is left waits for charging too.
            if (left != Indexer.Left.NOTHING) ReadJob.schedule(activity.applicationContext)
        }
    }
}
