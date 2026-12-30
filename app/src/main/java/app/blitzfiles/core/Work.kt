package app.blitzfiles.core

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.blitzfiles.NativeCore
import app.blitzfiles.design.Frame
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Background threads, shared by every activity instance in the process. */
object Work {
    /**
     * Asynchronous messages are not held back while a frame is pending. An ordinary message
     * waits until that frame has been drawn, so its own change needs a second one.
     */
    val main: Handler = Handler.createAsync(Looper.getMainLooper())
    val list: ExecutorService = Executors.newSingleThreadExecutor {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            it.run()
        }, "blitz-list")
    }
    /** Compares index listings with storage, so that a slow one never holds up [list]. */
    val check: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "blitz-check") }
    val stat: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "blitz-stat") }
    /** Stats whole folders to sort them, so that this never holds up [list]. */
    val sort: ExecutorService by lazy {
        Executors.newSingleThreadExecutor {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                it.run()
            }, "blitz-sort")
        }
    }
    /** Adds up what a folder holds, behind everything else. */
    val count: ExecutorService by lazy {
        Executors.newSingleThreadExecutor {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                it.run()
            }, "blitz-count")
        }
    }
    /** MediaStore's file times for searches by time, so that typing never waits for them. */
    val dates: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "blitz-dates") }
    }
    /** Home's numbers. */
    val home: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "blitz-home") }
    }
    val search: Handler by lazy {
        val thread = HandlerThread("blitz-search", Process.THREAD_PRIORITY_URGENT_DISPLAY)
        thread.start()
        Handler(thread.looper)
    }

    /** Lays out rows before they scroll into view. */
    val text: Handler by lazy {
        val thread = HandlerThread("blitz-text", Process.THREAD_PRIORITY_DISPLAY)
        thread.start()
        Handler(thread.looper)
    }

    /**
     * The last search ticket issued. Written on the main thread only. It lives here because the native
     * cancellation mark outlives activities, so tickets must never restart.
     */
    @Volatile
    var searchTicket = 0
}

/** Timings, in every build type. Never log names, paths or queries. */
object Perf {
    private var coldStartPending = true

    fun now() = SystemClock.elapsedRealtimeNanos()

    fun ms(from: Long, to: Long = now()) = "%.1f".format(java.util.Locale.ROOT, (to - from) / 1e6)

    fun log(message: String) {
        Log.i("BlitzPerf", message)
    }

    /** Main-thread time spent on rows since [Frame.reset]. */
    val frame = Frame()

    class Frame {
        var bindNs = 0L
        var layoutNs = 0L
        /** Recording the rows' drawing, not the GPU's work. */
        var drawNs = 0L

        fun reset() {
            bindNs = 0
            layoutNs = 0
            drawNs = 0
        }

        fun fields() = "bind=${us(bindNs)} layout=${us(layoutNs)} record=${us(drawNs)}"

        private fun us(ns: Long) = "%.1f".format(java.util.Locale.ROOT, ns / 1e6)
    }

    /** True once per process, for the first caller. */
    fun takeColdStart(): Boolean = coldStartPending.also { coldStartPending = false }
}

private const val REFRESH_INTERVAL_MS = 30_000L

/** Loads and refreshes the search index. All state is main-thread only. */
object SearchIndex {
    enum class State { NONE, READY, FAILED }

    var state = State.NONE
        private set
    var onChange: (() -> Unit)? = null

    private val thread = Executors.newSingleThreadExecutor { Thread(it, "blitz-index") }
    private var running = false
    private var opened = false
    private var startedAt: Long? = null
    /** Storage has differed from the index since the last refresh started. */
    private var stale = false
    private var waiting = false

    /** Refreshes soon after a difference, but not more than once per [REFRESH_INTERVAL_MS]. */
    fun outdated(cacheFile: ByteArray, root: ByteArray) {
        stale = true
        // A running refresh may have passed the change already; it calls back here when done.
        if (running || waiting) return
        val wait = startedAt?.let { it + REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime() } ?: 0
        if (wait <= 0) return update(cacheFile, root)
        waiting = true
        Work.main.postDelayed({
            waiting = false
            if (stale) outdated(cacheFile, root)
        }, wait)
    }

    /** The app has just changed storage itself: refreshes without waiting. */
    fun changedByUs(cacheFile: ByteArray, root: ByteArray) {
        stale = true
        // A running refresh may have passed the change already; it calls back here when done.
        if (!running) update(cacheFile, root)
        else app.blitzfiles.volumes.VolumeIndex.refresh()
    }

    fun update(cacheFile: ByteArray, root: ByteArray) {
        app.blitzfiles.volumes.VolumeIndex.refresh()
        if (running) return
        running = true
        stale = false
        startedAt = SystemClock.elapsedRealtime()
        val open = !opened
        opened = true
        thread.execute {
            if (open) {
                val start = Perf.now()
                val count = NativeCore.indexOpen(cacheFile, root)
                Perf.log("indexLoad ms=${Perf.ms(start)} count=$count")
                if (count > 0) Work.main.post { changed(State.READY) }
            }
            val start = Perf.now()
            val count = NativeCore.indexRefresh()
            Perf.log("indexRefresh ms=${Perf.ms(start)} count=$count")
            Work.main.post {
                running = false
                // A failed refresh leaves an index that was already loaded usable.
                changed(if (count >= 0 || state == State.READY) State.READY else State.FAILED)
                if (stale) outdated(cacheFile, root)
            }
        }
    }

    private fun changed(next: State) {
        state = next
        onChange?.invoke()
    }
}

/** Where the search index is kept, as the engine takes it. */
fun Context.indexFile() = File(cacheDir, "index.bin").absolutePath.toByteArray()
