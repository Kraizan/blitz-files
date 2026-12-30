package app.blitzfiles.ops

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.Choice
import app.blitzfiles.design.Message
import app.blitzfiles.design.MessageAction
import app.blitzfiles.doing

/** Starting an operation, and saying how it is going, how it went and if it was cut short. */
class OperationMessages(
    private val activity: Activity,
    private val views: BrowserViews,
) {
    lateinit var actions: Actions
    lateinit var browser: Browser

    private val dialogs get() = views.sheets

    /** Told what an operation took away and what it put there. */
    var onFiles: ((removed: Set<String>, written: Set<String>) -> Unit)? = null

    /** Set once the first listing may be acted on. */
    private var interrupted: Interrupted? = null

    fun listen() {
        Operations.onProgress = ::renderStatus
        Operations.onFinished = ::finished
        Operations.onLongCopy = ::askForNotifications
    }

    /** After the first frame, so that reading the marker costs it nothing. */
    fun started() {
        interrupted = Operations.takeInterrupted(activity)
        if (interrupted != null) actions.render()
    }

    fun stop() {
        Operations.onProgress = null
        Operations.onFinished = null
        Operations.onLongCopy = null
        if (activity.isFinishing) Session.clear()
    }

    /** Once, at the first long copy. A refusal changes nothing but the notification. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33 || !activity.hasWindowFocus()) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        val asked = activity.getSharedPreferences("notifications", Context.MODE_PRIVATE)
        if (asked.getBoolean("asked", false)) return
        asked.edit().putBoolean("asked", true).apply()
        activity.requestPermissions(arrayOf(permission), 0)
    }

    /** Starts [plan], or says that something else is running. */
    /** Starts [plan], or says that something else is running. */
    fun run(plan: Plan): Boolean {
        if (!Operations.start(activity, plan)) {
            if (!plan.started) views.say(R.string.busy)
            return false
        }
        interrupted = null
        actions.render()
        return true
    }

    private fun undo(finished: Finished) {
        // Shown once: a second tap finds another result, or none.
        if (Operations.finished !== finished) return
        val plan = finished.plan
        val done = finished.undoable
        val ids = done.map {
            when (val outcome = finished.outcomes[it]) {
                is Outcome.Done -> nameIn(outcome.path)
                is Outcome.Unconfirmed -> nameIn(outcome.path)
                else -> error("not undoable")
            }
        }
        // Keep both: undo never replaces what has taken a name since.
        run(Plan(OpKind.RESTORE, ids, done.map { plan.names[it] }, done.map { plan.folders[it] },
            conflict = Conflict.KEEP_BOTH))
    }

    // Progress and results

    /** Made once for each result: it can be long, and the message is drawn again often. */
    private var made: Pair<Finished, Report>? = null

    private fun reportOn(done: Finished): Report =
        made?.takeIf { it.first === done }?.second
            ?: activity.resources.report(done).also { made = done to it }

    private fun finished(done: Finished) {
        val plan = done.plan
        // Only what is certainly no longer where it was. The rest is read from storage again.
        val removed = HashSet<String>()
        if (plan.kind == OpKind.TRASH || plan.kind == OpKind.MOVE || plan.kind == OpKind.RENAME) {
            done.outcomes.forEachIndexed { i, outcome ->
                if (outcome is Outcome.Done) {
                    removed.add(keyOf(plan.sources[i]))
                }
            }
        }
        val written = HashSet<String>()
        for (outcome in done.outcomes) {
            when (outcome) {
                is Outcome.Done -> written.add(keyOf(outcome.path))
                is Outcome.Partial -> written.add(keyOf(outcome.path))
                is Outcome.Unconfirmed ->
                    if (outcome.path.isNotEmpty()) written.add(keyOf(outcome.path))
                else -> {}
            }
        }
        browser.refreshAfter(removed, written)
        onFiles?.invoke(removed, written)
        if (Session.binOpen) actions.bin.refresh()
        val report = reportOn(done)
        // The new folder is there to see.
        if (plan.kind == OpKind.NEW_FOLDER && report.success) Operations.finished = null
        actions.render()
        if (Operations.finished == null) views.notes.say(report.headline, R.drawable.ic_check)
    }

    fun renderStatus() {
        val running = Operations.running
        val done = Operations.finished
        val lost = interrupted
        views.notes.setStatus(when {
            running != null -> progressMessage(running)
            done != null && !actions.selection.selectionShown -> doneMessage(done)
            lost != null && !actions.selection.selectionShown -> lostMessage(lost)
            else -> null
        })
    }

    private fun progressMessage(running: Running): Message {
        val at = running.progress
        val kind = running.plan.kind
        val icon = iconOf(kind)
        // The copy being removed has no progress to show.
        if (running.cancel.get()) {
            return Message(running, icon, activity.getString(running.stopping), timed = false,
                dismissible = false)
        }
        val fraction = when {
            at == null -> 0f
            at.bytesTotal > 0 -> at.bytesDone.toFloat() / at.bytesTotal
            at.filesTotal > 0 -> at.filesDone.toFloat() / at.filesTotal
            else -> 0f
        }
        val counting = at != null && at.filesTotal > 1 && (kind == OpKind.COPY || kind == OpKind.MOVE)
        val text = if (!counting) activity.getString(kind.doing) else activity.getString(
            if (kind == OpKind.COPY) R.string.copying_of else R.string.moving_of,
            minOf(at!!.filesDone + 1, at.filesTotal).toInt(), at.filesTotal.toInt())
        val cancel = MessageAction(activity.getString(R.string.cancel), plain = true) {
            running.cancel.set(true)
            renderStatus()
            Operations.onServiceUpdate?.invoke()
        }
        return Message(running, icon, text, action = cancel, fraction = fraction, timed = false,
            dismissible = false)
    }

    private fun iconOf(kind: OpKind) = when (kind) {
        OpKind.COPY -> R.drawable.ic_copy
        OpKind.MOVE -> R.drawable.ic_move
        OpKind.TRASH, OpKind.DELETE -> R.drawable.ic_delete
        else -> R.drawable.ic_check
    }

    /**
     * What happened. With something to look at, it stays until swiped away, and the list of it
     * is where Undo is.
     */
    private fun doneMessage(done: Finished): Message {
        val report = reportOn(done)
        val wrong = report.problems.isNotEmpty() && !report.stopped
        // Part of a folder is there to be looked into, stopped or not.
        val partly = done.outcomes.any { it is Outcome.Partial }
        val undo = if (done.undoable.isEmpty()) null else activity.getString(R.string.undo)
        val action = when {
            wrong || partly -> MessageAction(activity.getString(R.string.details)) {
                dialogs.list(report.headline, report.problems,
                    undo?.let { Choice(it) { undo(done) } })
            }
            undo != null -> MessageAction(undo) { undo(done) }
            else -> null
        }
        val icon = when {
            wrong -> R.drawable.ic_warn
            done.plan.kind == OpKind.TRASH || done.plan.kind == OpKind.DELETE -> R.drawable.ic_delete
            done.plan.kind == OpKind.COPY || done.plan.kind == OpKind.MOVE -> iconOf(done.plan.kind)
            else -> R.drawable.ic_check
        }
        return Message(done, icon, report.headline, error = wrong, action = action,
            timed = !wrong && !partly) {
            if (Operations.finished === done) {
                Operations.finished = null
                actions.render()
            }
        }
    }

    /** The app closed in the middle of something. It stays until swiped away. */
    private fun lostMessage(lost: Interrupted): Message {
        val copy = lost.kind == OpKind.COPY
        var text = activity.getString(when (lost.kind) {
            OpKind.COPY -> R.string.interrupted_copy
            OpKind.DELETE -> R.string.interrupted_delete
            else -> R.string.interrupted
        })
        if (lost.total > 0) {
            text += " " + activity.getString(
                R.string.interrupted_count, lost.done.toInt(), lost.total.toInt())
        }
        val short = activity.getString(
            if (copy) R.string.interrupted_copy_short else R.string.interrupted_short)
        val details = MessageAction(activity.getString(R.string.details)) {
            aboutInterrupted(lost.kind, short, text)
        }
        return Message(lost, R.drawable.ic_warn, short, error = true, action = details,
            timed = false) {
            interrupted = null
            actions.render()
        }
    }

    /** What happened, with the way to the recycle bin if a copy left something there. */
    private fun aboutInterrupted(kind: OpKind, title: String, text: String) {
        // Looks through all of storage.
        Work.sort.execute {
            val left = kind != OpKind.DELETE &&
                !(Operations.files.listLeftovers() as? Listed.Ok)?.items.isNullOrEmpty()
            Work.main.post {
                if (activity.isDestroyed || dialogs.showing) return@post
                val open = Choice(activity.getString(R.string.open_bin)) { actions.bin.openBin() }
                val choices =
                    if (left || kind == OpKind.DELETE) arrayOf(open) else emptyArray()
                dialogs.ask(title, null, text, *choices, dismissal = R.string.close)
            }
        }
    }
}
