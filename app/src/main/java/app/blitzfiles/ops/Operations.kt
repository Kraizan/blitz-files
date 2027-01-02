package app.blitzfiles.ops

import app.blitzfiles.core.Volumes
import android.annotation.SuppressLint
import android.content.Context
import app.blitzfiles.OpService
import app.blitzfiles.announce
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.parentPath
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.external.Modes
import app.blitzfiles.collections.Collections
import app.blitzfiles.favourites.Favourites
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class OpKind { COPY, MOVE, TRASH, RESTORE, DELETE, RENAME, NEW_FOLDER, EXTRACT, COMPRESS, PUT_BACK }

/**
 * One confirmed operation. Everything it acts on is copied here when the user confirms, and it can
 * be started once.
 */
class Plan(
    val kind: OpKind,
    /** Paths; ids for restore and delete forever; the parent folder for a new folder. */
    sources: List<ByteArray>,
    /** For each source, its name as shown and whether it is a folder. */
    names: List<ByteArray>,
    folders: List<Boolean>,
    val dest: ByteArray? = null,
    /** For a restore with a [dest]: which items go there. The others go back where they were. */
    toDest: List<Boolean> = emptyList(),
    val conflict: Conflict = Conflict.SKIP,
    /** The new name, for a rename, a new folder or a new ZIP file. */
    val name: ByteArray? = null,
    /** For extracting one ZIP file: the paths inside it, empty for all. */
    val inner: List<ByteArray> = emptyList(),
    /** Whether each of [inner] is a folder. */
    val innerFolders: List<Boolean> = emptyList(),
    /** For extracting: the password, which is never written down. */
    val secret: ByteArray? = null,
    /** For putting a move or rename back: where each source was, and what it was. */
    val was: List<ByteArray> = emptyList(),
    val stamps: List<ByteArray> = emptyList(),
) {
    val sources = sources.toList()
    val names = names.toList()
    val folders = folders.toList()
    val toDest = toDest.toList()
    var started = false
    /** Told on the operations' thread, once favourites and collections have followed. */
    var followed: ((List<Outcome>) -> Unit)? = null
    /** What [followed] is to be for the operation that undoes this one. */
    var undone: ((List<Outcome>) -> Unit)? = null
    /** For a move to the bin from "Free up space": the bytes of each source. */
    var freeable: List<Long>? = null
}

/** Makes something new and leaves its sources: undone by moving what it made to the bin. */
val OpKind.makes get() = this == OpKind.EXTRACT || this == OpKind.COMPRESS

/** Takes its sources from where they were. */
val OpKind.takes
    get() = this == OpKind.MOVE || this == OpKind.TRASH || this == OpKind.RENAME ||
        this == OpKind.PUT_BACK

/** Why an operation was cancelled by something other than the user. */
enum class Stop {
    /** Android's time limit for work in the background. */
    TIME_LIMIT,
    /** Android didn't let it run in the background. */
    REFUSED,
}

class Running(val plan: Plan) {
    val cancel = AtomicBoolean()
    var progress: Progress? = null
    var stop: Stop? = null
    /** The foreground service has been asked for. */
    var inService = false
}

/** What to say between Cancel, or a stop, and the end. */
val Running.stopping: Int
    get() = when {
        plan.kind != OpKind.COPY -> R.string.stopping
        stop != null -> R.string.stopping_copy
        else -> R.string.cancelled_copy
    }

class Finished(
    val plan: Plan, val outcomes: List<Outcome>, val stop: Stop? = null,
    /** The name of a card or drive that was taken out while this ran. */
    val lost: String? = null,
    /** Of a move or rename that can be put back: what each source was, before it. */
    val stamps: List<ByteArray> = emptyList(),
) {
    /**
     * Which outcomes Undo takes back: what this action put in the bin, what it made, or what it
     * renamed or moved, where [stamps] were taken to know it again.
     */
    val undoable: List<Int> = outcomes.indices.filter {
        val outcome = outcomes[it]
        when {
            plan.kind == OpKind.MOVE || plan.kind == OpKind.RENAME ->
                outcome is Outcome.Done && stamps.getOrNull(it)?.isNotEmpty() == true
            plan.kind != OpKind.TRASH && !plan.kind.makes -> false
            else -> outcome is Outcome.Done ||
                plan.kind.makes && outcome is Outcome.Partial ||
                outcome is Outcome.Unconfirmed && outcome.path.isNotEmpty()
        }
    }
}

/**
 * Whether a move or rename can be taken back exactly. Not a move that went to another volume,
 * nor one that was allowed to replace or merge anything.
 */
fun canPutBack(kind: OpKind, conflict: Conflict, acrossVolumes: Boolean) = when (kind) {
    OpKind.RENAME -> true
    OpKind.MOVE -> !acrossVolumes && (conflict == Conflict.SKIP || conflict == Conflict.KEEP_BOTH)
    else -> false
}

/** What was known of an operation that the process died during. */
class Interrupted(val kind: OpKind, val done: Long, val total: Long)

private const val MARKER = "operation"
private const val MARKER_DONE = "done"
private const val MARKER_TOTAL = "total"
private const val KEPT = "result"
private const val KEPT_LINES = "result_lines"
/** A sheet lists no more lines than this. */
private const val KEPT_MOST = 201
private const val PROGRESS_NS = 100_000_000L
private const val MARKER_NS = 1_000_000_000L
/** Anything still running after this goes to the foreground service. */
private const val LONG_MS = 2_000L

/**
 * Runs one operation at a time, apart from any activity, so that it carries on while the user is
 * elsewhere. All state is main-thread.
 */
// commit, not apply: the marker must be on disk before the operation starts.
@SuppressLint("ApplySharedPref")
object Operations {
    /** The only place that names the implementation. */
    val files: FileOps = NativeFileOps { storageRootPath().toByteArray() }

    private val thread = Executors.newSingleThreadExecutor { Thread(it, "blitz-ops") }

    var running: Running? = null
        private set
    /** The last operation's results, until dismissed or replaced. */
    var finished: Finished? = null
    var onProgress: (() -> Unit)? = null
    var onFinished: ((Finished) -> Unit)? = null
    /** A copy is taking long: the time to ask for the notification permission. */
    var onLongCopy: (() -> Unit)? = null
    /** The foreground service's view of progress and of the end. */
    var onServiceUpdate: (() -> Unit)? = null

    /** Folders, and trees, that this process has changed: the index may be behind for them. */
    private val changedFolders = HashSet<String>()
    private val changedTrees = HashSet<String>()

    @Synchronized
    fun isChanged(dir: ByteArray): Boolean {
        if (changedFolders.isEmpty() && changedTrees.isEmpty()) return false
        if (keyOf(dir) in changedFolders) return true
        var at = dir
        while (at.isNotEmpty()) {
            if (keyOf(at) in changedTrees) return true
            at = parentPath(at)
        }
        return false
    }

    @Synchronized
    private fun markChanged(plan: Plan, outcomes: List<Outcome>) {
        fun item(path: ByteArray) {
            if (path.isEmpty()) return
            changedFolders.add(keyOf(parentPath(path)))
            changedTrees.add(keyOf(path))
        }
        // Only these take their sources away. The others' sources are unchanged, or are ids.
        if (plan.kind.takes) plan.sources.forEach(::item)
        plan.dest?.let { changedFolders.add(keyOf(it)) }
        for (outcome in outcomes) {
            when (outcome) {
                is Outcome.Done -> item(outcome.path)
                is Outcome.Partial -> item(outcome.path)
                is Outcome.Unconfirmed -> item(outcome.path)
                else -> {}
            }
        }
    }

    /** False if another operation is running, or [plan] was started before. */
    fun start(context: Context, plan: Plan): Boolean {
        if (running != null || plan.started) return false
        plan.started = true
        val next = Running(plan)
        running = next
        finished = null
        val app = context.applicationContext
        Volumes.start(app)
        // A long one goes to the service now, while the app is sure to be visible. A move is as
        // long as a copy when it goes to or from a card or drive.
        val across = plan.kind == OpKind.MOVE &&
            plan.sources.any { Volumes.of(it)?.path != Volumes.of(plan.dest!!)?.path }
        val long = plan.kind == OpKind.COPY || plan.kind.makes || across
        if (long) OpService.begin(app, next)
        Work.main.postDelayed({
            if (running !== next) return@postDelayed
            OpService.begin(app, next)
            if (long) onLongCopy?.invoke()
        }, LONG_MS)
        thread.execute {
            // Written before anything changes: if the process dies, the next start says so.
            marker(app).edit().clear().putInt(MARKER, plan.kind.ordinal).commit()
            var reported = 0L
            var saved = 0L
            // Called on the main thread.
            val progress = { at: Progress ->
                val now = Perf.now()
                if (now - saved >= MARKER_NS && running === next) {
                    saved = now
                    marker(app).edit().putLong(MARKER_DONE, at.filesDone)
                        .putLong(MARKER_TOTAL, at.filesTotal).apply()
                }
                if (now - reported >= PROGRESS_NS || at.filesDone >= at.filesTotal) {
                    reported = now
                    if (running === next) {
                        next.progress = at
                        onProgress?.invoke()
                        onServiceUpdate?.invoke()
                    }
                }
            }
            Volumes.await()
            // The volumes this works on, to say so if one is taken out meanwhile.
            val used = (plan.sources + listOfNotNull(plan.dest)).mapNotNull(Volumes::of).distinct()
            val elsewhere = plan.kind == OpKind.MOVE && plan.sources.any {
                Volumes.of(it)?.path != Volumes.of(plan.dest!!)?.path
            }
            var stamps = emptyList<ByteArray>()
            val outcomes = try {
                // Before anything moves: this is what Undo knows each item by.
                if (canPutBack(plan.kind, plan.conflict, elsewhere)) {
                    stamps = files.stamps(plan.sources)
                }
                Turns.take(Priority.COPY) { run(plan, progress, next.cancel) }!!
            } catch (t: Throwable) {
                emptyList()
            }
            // Nothing is known of an item without a result: it may have been acted on.
            val all = List(plan.sources.size) { outcomes.getOrNull(it) ?: unknownOutcome() }
            markChanged(plan, all)
            Favourites.follow(app, plan, all)
            Collections.follow(app, plan, all)
            plan.followed?.invoke(all)
            val lost = used.firstOrNull { !Volumes.isThere(it) }?.label
            Volumes.refresh()
            Work.main.post {
                running = null
                // Here, after any late save of the progress.
                marker(app).edit().clear().commit()
                val done = Finished(plan, all, next.stop, lost, stamps)
                finished = done
                onFinished?.invoke(done)
                onServiceUpdate?.invoke()
                // After the service has gone, so that this takes the place of what it said.
                announce(app, done, next.inService)
            }
        }
        return true
    }

    private fun run(plan: Plan, progress: (Progress) -> Unit, cancel: AtomicBoolean): List<Outcome> =
        when (plan.kind) {
            OpKind.COPY ->
                files.copy(plan.sources, plan.dest!!, plan.conflict, progress, cancel)
            OpKind.MOVE ->
                files.moveTo(plan.sources, plan.dest!!, plan.conflict, progress, cancel)
            OpKind.TRASH -> files.trash(plan.sources, progress, cancel)
            OpKind.RESTORE -> restore(plan, progress, cancel)
            OpKind.DELETE -> files.deleteForever(plan.sources, progress, cancel)
            OpKind.RENAME -> listOf(files.rename(plan.sources.single(), plan.name!!))
            OpKind.NEW_FOLDER -> listOf(files.createDir(plan.sources.single(), plan.name!!))
            OpKind.EXTRACT -> plan.sources.map {
                if (cancel.get()) Outcome.Skipped(SkipReason.CANCELLED)
                else files.extract(it, plan.inner, plan.dest ?: parentPath(it), plan.secret,
                    progress, cancel)
            }
            OpKind.COMPRESS ->
                files.compress(plan.sources, plan.dest!!, plan.name!!, progress, cancel)
            OpKind.PUT_BACK ->
                files.putBack(plan.sources, plan.stamps, plan.was, progress, cancel)
        }

    /** Items with a record go back where they were; those marked go to the chosen folder. */
    private fun restore(
        plan: Plan, progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome> {
        val dest = plan.dest
            ?: return files.restore(plan.sources, plan.conflict, progress, cancel)
        val (there, back) = plan.sources.indices.partition { plan.toDest[it] }
        val outcomes = arrayOfNulls<Outcome>(plan.sources.size)
        fun part(at: List<Int>, before: Int, call: (List<ByteArray>, (Progress) -> Unit) -> List<Outcome>) {
            if (at.isEmpty()) return
            val results = call(at.map { plan.sources[it] }) {
                progress(Progress(0, 0, before + it.filesDone, plan.sources.size.toLong()))
            }
            at.forEachIndexed { i, source -> outcomes[source] = results.getOrNull(i) }
        }
        part(back, 0) { ids, report -> files.restore(ids, plan.conflict, report, cancel) }
        part(there, back.size) { ids, report ->
            files.restoreTo(ids, dest, plan.conflict, report, cancel)
        }
        return outcomes.map { it ?: unknownOutcome() }
    }

    private fun marker(context: Context) =
        context.getSharedPreferences(
            // Each process keeps its own record.
            if (Modes.active) "operation-external" else "operation", Context.MODE_PRIVATE)

    /** A result that was announced while Blitz was away, for [takeKept]. */
    fun keep(context: Context, report: Report) {
        marker(context).edit().putString(KEPT, report.headline)
            .putString(KEPT_LINES, report.problems.take(KEPT_MOST).joinToString("\n"))
            .apply()
    }

    /** The result kept by [keep] that nothing has shown yet, if any. Forgets it. */
    fun takeKept(context: Context): Report? {
        val marker = marker(context)
        val headline = marker.getString(KEPT, null) ?: return null
        val lines = marker.getString(KEPT_LINES, "").orEmpty()
        marker.edit().remove(KEPT).remove(KEPT_LINES).apply()
        val problems = if (lines.isEmpty()) emptyList() else lines.split("\n")
        return Report(headline, problems, problems.isEmpty())
    }

    /** The operation that the process died during, if it did. Forgets it. */
    fun takeInterrupted(context: Context): Interrupted? {
        if (running != null) return null
        val marker = marker(context)
        val kind = OpKind.entries.getOrNull(marker.getInt(MARKER, -1)) ?: return null
        val found = Interrupted(kind, marker.getLong(MARKER_DONE, 0), marker.getLong(MARKER_TOTAL, 0))
        marker.edit().clear().apply()
        return found
    }
}
