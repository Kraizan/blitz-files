package app.blitzfiles.ops

import android.content.res.Resources
import app.blitzfiles.R
import app.blitzfiles.core.nameIn

/** What an operation did, in words. [success] only if every item was completely done. */
class Report(
    val headline: String, val problems: List<String>, val success: Boolean,
    /** The user stopped it, and nothing else went wrong. */
    val stopped: Boolean = false,
)

/** "3 files", "1 folder" or "4 items". */
fun Resources.counted(folders: List<Boolean>): String {
    val count = folders.size
    val inFolders = folders.count { it }
    val plural = when (inFolders) {
        0 -> R.plurals.files
        count -> R.plurals.folder_count
        else -> R.plurals.items
    }
    return getQuantityString(plural, count, count)
}

private fun text(bytes: ByteArray) = String(bytes, Charsets.UTF_8)

private fun Resources.reason(reason: SkipReason) = getString(when (reason) {
    SkipReason.EXISTS -> R.string.skip_exists
    SkipReason.SAME_ITEM -> R.string.skip_same
    SkipReason.SYMLINK -> R.string.skip_link
    SkipReason.SPECIAL -> R.string.skip_special
    SkipReason.NO_RECORD -> R.string.skip_no_record
    SkipReason.CANCELLED -> R.string.skip_cancelled
    SkipReason.INSIDE_REPLACED -> R.string.skip_inside_replaced
})

/** Why nothing was done, and what to do next. */
fun Resources.errorText(error: Int): String = when (error) {
    ENOENT -> getString(R.string.error_gone)
    1, 13 -> getString(R.string.error_not_allowed)
    16 -> getString(R.string.busy)
    17 -> getString(R.string.error_exists)
    18 -> getString(R.string.error_other_volume)
    ENODEV -> getString(R.string.error_not_ready)
    22 -> getString(R.string.error_invalid)
    28 -> getString(R.string.error_space)
    36 -> getString(R.string.error_name_long)
    116 -> getString(R.string.error_changed)
    else -> getString(R.string.error_storage, error)
}

fun Resources.report(finished: Finished): Report {
    val tally = tally(finished)
    if (tally.onlyCancelled(finished)) {
        return Report(cancelledHeadline(finished.plan, tally), tally.problems, false, stopped = true)
    }
    val parts = ArrayList<String>()
    if (finished.stop != null && tally.problems.isNotEmpty()) {
        parts.add(getString(
            if (finished.stop == Stop.TIME_LIMIT) R.string.stopped_time else R.string.stopped_refused))
    }
    // First, since it is what needs looking at.
    if (tally.unconfirmed > 0) {
        parts.add(getQuantityString(R.plurals.unconfirmed, tally.unconfirmed, tally.unconfirmed))
    }
    mainPart(finished.plan.kind, tally)?.let(parts::add)
    parts.addAll(countsOfTheRest(finished, tally))
    onlyReason(finished, tally)?.let(parts::add)
    return Report(parts.joinToString(". "), tally.problems, tally.problems.isEmpty())
}

/** The items of an operation, counted by how each ended. */
private class Tally(
    /** A copy or move may have been stopped partway; anything else was never begun. */
    val begun: Boolean,
) {
    /** Whether each completely done item is a folder. */
    val done = ArrayList<Boolean>()
    var failed = 0
    var skipped = 0
    var cancelled = 0
    var partial = 0
    var unconfirmed = 0
    val problems = ArrayList<String>()

    val cancelledText get() =
        if (begun) R.string.cancelled_unfinished else R.string.skip_cancelled

    /** Stopped by the user and nothing else amiss: that is not an error. */
    fun onlyCancelled(finished: Finished) =
        finished.stop == null && failed + skipped + unconfirmed == 0 &&
            finished.outcomes.all { outcome ->
                outcome !is Outcome.Partial || outcome.skipped.isNotEmpty() &&
                    outcome.skipped.all { it.reason == SkipReason.CANCELLED }
            } && (cancelled > 0 || partial > 0)
}

private fun Resources.tally(finished: Finished): Tally {
    val plan = finished.plan
    val tally = Tally(plan.kind == OpKind.COPY || plan.kind == OpKind.MOVE)
    fun problem(name: ByteArray, what: String) =
        tally.problems.add(getString(R.string.problem_line, text(name), what))

    finished.outcomes.forEachIndexed { i, outcome ->
        val name = plan.names[i]
        when (outcome) {
            is Outcome.Done -> tally.done.add(plan.folders[i])
            is Outcome.Partial -> {
                tally.partial++
                problem(name, getString(when (plan.kind) {
                    OpKind.DELETE -> R.string.problem_partly_deleted
                    OpKind.RESTORE -> R.string.problem_partly_restored
                    else -> R.string.problem_partial
                }))
                outcome.skipped.forEach { problem(nameIn(it.path), reason(it.reason)) }
            }
            is Outcome.Unconfirmed -> {
                tally.unconfirmed++
                problem(name, getString(R.string.problem_unconfirmed))
                outcome.skipped.forEach { problem(nameIn(it.path), reason(it.reason)) }
            }
            is Outcome.Skipped -> if (outcome.reason == SkipReason.CANCELLED) {
                tally.cancelled++
                problem(name, getString(tally.cancelledText))
            } else {
                tally.skipped++
                problem(name, reason(outcome.reason))
            }
            is Outcome.Failed -> {
                tally.failed++
                problem(name, errorText(outcome.error))
            }
        }
    }
    return tally
}

/** What was done, or that nothing was, unless some of it only partly or uncertainly. */
private fun Resources.mainPart(kind: OpKind, tally: Tally): String? {
    val done = tally.done
    return if (done.isNotEmpty()) {
        when (kind) {
            OpKind.COPY -> getString(R.string.did_copy, counted(done))
            OpKind.MOVE -> getString(R.string.did_move, counted(done))
            OpKind.TRASH -> getString(R.string.did_trash, counted(done))
            OpKind.RESTORE -> getString(R.string.did_restore, counted(done))
            OpKind.DELETE -> getString(R.string.did_delete, counted(done))
            OpKind.RENAME -> getString(R.string.did_rename)
            OpKind.NEW_FOLDER -> getString(R.string.did_new_folder)
        }
    } else if (tally.partial + tally.unconfirmed == 0) {
        getString(when (kind) {
            OpKind.COPY -> R.string.none_copy
            OpKind.MOVE -> R.string.none_move
            OpKind.TRASH -> R.string.none_trash
            OpKind.RESTORE -> R.string.none_restore
            OpKind.DELETE -> R.string.none_delete
            OpKind.RENAME -> R.string.none_rename
            OpKind.NEW_FOLDER -> R.string.none_new_folder
        })
    } else null
}

/** How many were done partly, skipped, cancelled and failed. */
private fun Resources.countsOfTheRest(finished: Finished, tally: Tally): List<String> {
    val parts = ArrayList<String>()
    val kind = finished.plan.kind
    val partial = tally.partial
    val skipped = tally.skipped
    val cancelled = tally.cancelled
    val failed = tally.failed
    if (partial > 0) {
        parts.add(getQuantityString(when (kind) {
            OpKind.DELETE -> R.plurals.partly_deleted
            OpKind.RESTORE -> R.plurals.partly_restored
            else -> R.plurals.partial
        }, partial, partial))
    }
    if (skipped > 0) parts.add(getQuantityString(R.plurals.skipped, skipped, skipped))
    if (cancelled > 0 && finished.outcomes.size > 1) {
        parts.add(getQuantityString(
            if (tally.begun) R.plurals.cancelled_unfinished else R.plurals.cancelled_unstarted,
            cancelled, cancelled))
    }
    if (failed > 0) parts.add(getQuantityString(R.plurals.failed, failed, failed))
    return parts
}

/** With one item there is room to say why. */
private fun Resources.onlyReason(finished: Finished, tally: Tally): String? {
    val outcomes = finished.outcomes
    if (outcomes.size != 1 || tally.failed + tally.skipped + tally.cancelled != 1) return null
    return when (val only = outcomes[0]) {
        is Outcome.Failed -> errorText(only.error)
        is Outcome.Skipped ->
            if (only.reason == SkipReason.CANCELLED) getString(tally.cancelledText)
            else reason(only.reason)
        else -> ""
    }.replaceFirstChar { it.uppercase() }
}

private fun Resources.cancelledHeadline(plan: Plan, tally: Tally): String {
    val done = tally.done
    return when {
        done.isNotEmpty() -> getString(when (plan.kind) {
            OpKind.MOVE -> R.string.cancelled_moved
            OpKind.TRASH -> R.string.cancelled_binned
            OpKind.RESTORE -> R.string.cancelled_restored
            OpKind.DELETE -> R.string.cancelled_deleted
            else -> R.string.cancelled_copied
        }, done.size, counted(plan.folders))
        tally.partial > 0 -> getString(R.string.cancelled_part)
        else -> getString(when (plan.kind) {
            OpKind.COPY -> R.string.copy_cancelled
            OpKind.MOVE -> R.string.move_cancelled
            else -> R.string.cancelled_short
        })
    }
}
