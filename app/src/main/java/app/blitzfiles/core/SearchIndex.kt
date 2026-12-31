package app.blitzfiles.core

import android.os.Process
import android.os.SystemClock
import app.blitzfiles.NativeCore
import app.blitzfiles.volumes.VolumeIndex

private const val REFRESH_INTERVAL_MS = 30_000L
/** The longest that walks are put off while storage keeps changing and nobody searches. */
private const val LONGEST_INTERVAL_MS = 5 * 60_000L

/** How long a refresh waits at [now] after one that started at [startedAt], if any did. */
fun refreshWait(startedAt: Long?, now: Long, interval: Long = REFRESH_INTERVAL_MS) =
    startedAt?.let { maxOf(0, it + interval - now) } ?: 0

/**
 * The time to leave before the walk after one that follows its [last] by [since]: twice as long
 * while differences keep coming, as through a long download or copy, and the shortest again
 * once they stop.
 */
fun refreshInterval(last: Long, since: Long?) =
    if (since == null || since > last * 2) REFRESH_INTERVAL_MS
    else minOf(last * 2, LONGEST_INTERVAL_MS)

/** Loads and refreshes the search index. All state is main-thread, but for what says so. */
object SearchIndex {
    enum class State { NONE, READY, FAILED }

    var state = State.NONE
        private set
    /** Told when the index differs from what it was, and of the first one. */
    var onChange: (() -> Unit)? = null

    private var running = false
    /** The index is, or is about to be, in the engine. */
    @Volatile
    var opened = false
        private set
    private var startedAt: Long? = null
    private var interval = REFRESH_INTERVAL_MS
    /** The next walk is not one of a run of differences: it starts the spacing again. */
    private var fresh = false
    /** Storage has differed from the index since the last refresh started. */
    private var stale = false
    private var waiting: Runnable? = null
    /** The user is searching: a walk goes before other background work, and isn't put off. */
    @Volatile
    private var wanted = false

    /**
     * Blitz is in front again, and other apps may have changed storage while it wasn't: walks
     * again, unless that was done moments ago.
     */
    fun resumed(cacheFile: ByteArray, root: ByteArray) {
        if (!opened) return
        startAgain()
        outdated(cacheFile, root)
    }

    /** Search has been opened or left. What it was waiting for is walked for now. */
    fun searching(on: Boolean, cacheFile: ByteArray, root: ByteArray) {
        wanted = on
        Turns.wake()
        if (!on) return
        startAgain()
        if (stale) outdated(cacheFile, root)
    }

    private fun startAgain() {
        interval = REFRESH_INTERVAL_MS
        fresh = true
    }

    /** Refreshes soon after a difference, but not more than once per interval. */
    fun outdated(cacheFile: ByteArray, root: ByteArray) {
        stale = true
        // A running refresh may have passed the change already; it calls back here when done.
        if (running) return
        waiting?.let(Work.main::removeCallbacks)
        waiting = null
        val wait = refreshWait(startedAt, SystemClock.elapsedRealtime(), interval)
        if (wait == 0L) return update(cacheFile, root)
        waiting = Runnable {
            waiting = null
            if (stale) outdated(cacheFile, root)
        }.also { Work.main.postDelayed(it, wait) }
    }

    /** The app has just changed storage itself: refreshes without waiting. */
    fun changedByUs(cacheFile: ByteArray, root: ByteArray) {
        stale = true
        startAgain()
        // A running refresh may have passed the change already; it calls back here when done.
        if (!running) update(cacheFile, root)
        else VolumeIndex.refresh()
    }

    fun update(cacheFile: ByteArray, root: ByteArray) {
        VolumeIndex.refresh()
        if (running) return
        running = true
        stale = false
        waiting?.let(Work.main::removeCallbacks)
        waiting = null
        val now = SystemClock.elapsedRealtime()
        interval = if (wanted || fresh) REFRESH_INTERVAL_MS
            else refreshInterval(interval, startedAt?.let { now - it })
        fresh = false
        startedAt = now
        val open = !opened
        opened = true
        Work.index.execute {
            // The first walk makes what a search needs. The engine's threads take it too.
            Process.setThreadPriority(if (open || wanted) Process.THREAD_PRIORITY_DEFAULT
                else Process.THREAD_PRIORITY_BACKGROUND)
            if (open) {
                val start = Perf.now()
                val count = NativeCore.indexOpen(cacheFile, root)
                Perf.log("indexLoad ms=${Perf.ms(start)} count=$count")
                if (count > 0) Work.main.post { changed(State.READY) }
            }
            val count = Turns.take(Priority.REFRESH, hurry = { open || wanted }) {
                val start = Perf.now()
                NativeCore.indexRefresh().also {
                    Perf.log("indexRefresh ms=${Perf.ms(start)} count=$it")
                }
            } ?: NativeCore.UNCHANGED
            Work.main.post {
                running = false
                // With nothing new, nothing that is on screen or known needs looking at again.
                if (count != NativeCore.UNCHANGED || state != State.READY) {
                    // A failed refresh leaves an index that was already loaded usable.
                    val usable = count >= 0 || count == NativeCore.UNCHANGED || state == State.READY
                    changed(if (usable) State.READY else State.FAILED)
                }
                if (stale) outdated(cacheFile, root)
            }
        }
    }

    /** Another has walked storage, and found [count] as a refresh gives it. */
    fun walked(count: Int) {
        if (count >= 0) Work.main.post { changed(State.READY) }
    }

    private fun changed(next: State) {
        state = next
        onChange?.invoke()
    }
}
