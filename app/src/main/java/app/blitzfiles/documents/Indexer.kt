package app.blitzfiles.documents

import android.annotation.SuppressLint
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import app.blitzfiles.NativeCore
import app.blitzfiles.collections.Suggestions
import app.blitzfiles.core.Cancel
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Priority
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.storageRootPath
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

private const val NO_NAME_INDEX = -2

/**
 * Keeps the index of documents up to date, a run at a time on one
 * background thread. A run stops between two pages when told to.
 */
object Indexer {
    /** What a run leaves to do. */
    enum class Left {
        NOTHING,
        MORE,
        /** The index can't be written, as when storage is full: not to be tried again soon. */
        STUCK,
    }

    class Run internal constructor() {
        internal val cancel = Cancel()

        /** From any thread. */
        fun stop() = cancel.cancel()
    }

    /** Set when the files may have changed since the list of documents was last made. */
    @Volatile
    var outdated = true

    /** The last run asked for. */
    private var last: Run? = null

    /** Kept between runs, with its process and a half-read file; only the documents thread. */
    @SuppressLint("StaticFieldLeak") // It holds the application's context.
    private var reader: TextReader? = null
    private var closing: ScheduledFuture<*>? = null

    /**
     * Brings the list of documents up to date, reads those that are new or changed until
     * [budgetMs] is up. [rescan] first walks
     * storage, as when no screen has done so. [done] is told on the main thread what is left.
     * Main thread.
     */
    fun start(context: Context, budgetMs: Long, rescan: Boolean, done: (Left) -> Unit): Run {
        val app = context.applicationContext
        val run = Run()
        last = run
        Work.documents.execute {
            var left = Left.NOTHING
            try {
                left = work(app, run, budgetMs, rescan)
            } finally {
                Work.main.post { done(left) }
            }
        }
        return run
    }

    /** Removes what was read, after any run, if it is no longer wanted. */
    fun settingChanged(context: Context, then: () -> Unit) {
        val app = context.applicationContext
        last?.stop()
        Work.documents.execute {
            if (!Documents.searching(app)) {
                close()
                Documents.clear(app)
            }
            outdated = true
            work(app, Run(), 0, rescan = false)
            Work.main.post(then)
        }
    }

    /** Runs [work], which the user waits for, and gives its answer to [then]. */
    fun <T> background(work: () -> T, then: (T) -> Unit) {
        Work.documents.execute {
            val made = work()
            Work.main.post { then(made) }
        }
    }

    /** Low battery and battery saver stop everything. */
    fun powerAllows(context: Context): Boolean {
        if (context.getSystemService(PowerManager::class.java).isPowerSaveMode) return false
        val battery = context.getSystemService(BatteryManager::class.java)
        return battery.isCharging || battery.getIntProperty(
            BatteryManager.BATTERY_PROPERTY_CAPACITY) > DocumentLimits.LOW_BATTERY
    }

    private fun close() {
        reader?.close()
        reader = null
    }

    private fun work(context: Context, run: Run, budgetMs: Long, rescan: Boolean): Left {
        val from = SystemClock.elapsedRealtime()
        val reading = Documents.searching(context)
        Documents.open(context)
        if (outdated || rescan) {
            val root = storageRootPath().toByteArray()
            if (rescan) {
                // Loading the saved index over one in use would put it back.
                if (!SearchIndex.opened) NativeCore.indexOpen(context.indexFile(), root)
                Turns.take(Priority.REFRESH, run.cancel) { NativeCore.indexRefresh() }
                    ?.let(SearchIndex::walked)
            }
            val start = Perf.now()
            val changed = NativeDocs.sync(root, reading)
            // The walk hasn't happened yet: the next run tries again.
            if (changed == NO_NAME_INDEX) return Left.MORE
            if (changed < 0) return Left.STUCK
            outdated = false
            Perf.log("docsSync ms=${Perf.ms(start)} changed=$changed")
        }
        var left = Left.NOTHING
        var read = 0
        var texts = 0
        val batch = Perf.now()
        // Read and not yet written, and failed in this run: both are still pending.
        val unwritten = HashSet<String>()
        val failed = HashSet<String>()
        fun write(): Boolean {
            if (NativeDocs.commit() < 0) left = Left.STUCK
            unwritten.clear()
            return left != Left.STUCK
        }
        while (reading && !run.cancel.cancelled) {
            val most = DocumentLimits.BATCH + unwritten.size + failed.size
            val stats = LongArray(most * 2)
            val list = PackedList(NativeDocs.pending(most, stats))
            val next = (0 until maxOf(0, list.count)).firstOrNull {
                val key = keyOf(list.entry(it))
                key !in unwritten && key !in failed
            } ?: break
            if (SystemClock.elapsedRealtime() - from >= budgetMs || !powerAllows(context)) {
                left = Left.MORE
                break
            }
            val path = list.entry(next)
            val size = stats[next * 2]
            val mtime = stats[next * 2 + 1]
            // Read before there were titles: only the first page is looked at.
            val titleOnly = list.type(next) == 1
            val start = Perf.now()
            closing?.cancel(false)
            val reader = reader ?: TextReader(context, "index").also { reader = it }
            val got = Turns.take(Priority.READING, run.cancel) {
                if (!titleOnly) reader.read(path, size, mtime, run.cancel)
                else reader.title(path, size, run.cancel)?.let {
                    TextReader.Reading(NativeDocs.READ, emptyArray(), it)
                }
            }
            if (got == null) {
                left = Left.MORE
                break
            }
            val kept = NativeDocs.add(path, size, mtime, got.status, got.pages, got.title) >= 0
            // A file that failed stays pending: it is tried once more in a later run.
            if (!kept || got.status == NativeDocs.FAILED) failed.add(keyOf(path))
            else unwritten.add(keyOf(path))
            Perf.log("docsRead ms=${Perf.ms(start)} status=${got.status} pages=${got.pages.size}")
            read++
            // Titles change nothing that groups are made of.
            if (!titleOnly) texts++
            val full = if (titleOnly) DocumentLimits.TITLE_BATCH else DocumentLimits.BATCH
            if (unwritten.size + failed.size >= full && !write()) break
        }
        if (read > 0) write()
        closing?.cancel(false)
        closing = Work.documents.schedule(::close, DocumentLimits.KEEP_MS, TimeUnit.MILLISECONDS)
        if (left == Left.NOTHING && (run.cancel.cancelled || failed.isNotEmpty())) left = Left.MORE
        if (read > 0) {
            val progress = Documents.progress(context)
            Perf.log("docsBatch ms=${Perf.ms(batch)} read=$read left=${progress.pending} " +
                "indexBytes=${progress.bytes}")
        }
        // After the reading, and only if something they come from has changed.
        if (!run.cancel.cancelled) {
            Turns.take(Priority.READING, run.cancel) { Suggestions.refresh(context) }
        }
        return left
    }
}
