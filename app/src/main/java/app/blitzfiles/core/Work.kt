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
import java.util.concurrent.ScheduledExecutorService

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
    /** Adds up folders for a sort by size. The engine's threads take its priority. */
    val sizes: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "blitz-sizes") }
    }
    /** Home's numbers. */
    val home: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "blitz-home") }
    }
    /** Walks storage for the search index. */
    val index: ExecutorService by lazy { single("blitz-index") }
    /** The same for cards and drives. */
    val volumes: ExecutorService by lazy { single("blitz-volume-index", Process.THREAD_PRIORITY_BACKGROUND) }
    /** Reads documents and groups them. */
    val documents: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { thread("blitz-docs", Process.THREAD_PRIORITY_BACKGROUND, it) }
    }
    /** What the user does to groups and saved searches, which waits behind no reading. */
    val groups: ExecutorService by lazy { single("blitz-groups") }

    private fun thread(name: String, priority: Int, body: Runnable) = Thread({
        Process.setThreadPriority(priority)
        body.run()
    }, name)

    private fun single(name: String, priority: Int = Process.THREAD_PRIORITY_DEFAULT) =
        Executors.newSingleThreadExecutor { thread(name, priority, it) }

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

/** Where the search index is kept, as the engine takes it. */
fun Context.indexFile() = File(cacheDir, "index.bin").absolutePath.toByteArray()
