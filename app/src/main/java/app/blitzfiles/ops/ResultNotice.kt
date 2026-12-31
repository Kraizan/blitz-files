package app.blitzfiles.ops

import android.content.res.Resources
import app.blitzfiles.R

private const val ENOSPC = 28

/** Whether any of the app's activities is on screen. Main thread. */
object Screen {
    var started = 0
    val shown get() = started > 0
}

/**
 * Whether the end of an operation is worth a notification: a long copy, move, extract or compress
 * that ended out of sight, unless the user stopped it.
 */
fun announces(kind: OpKind, long: Boolean, onScreen: Boolean, stoppedByUser: Boolean) =
    long && !onScreen && !stoppedByUser &&
        (kind == OpKind.COPY || kind == OpKind.MOVE || kind.makes)

/** What the notification says. [publicTitle] is for the lock screen: it has no names. */
class Notice(val title: String, val text: String?, val publicTitle: String)

/** [folder] is the name of where a copy or move went. */
fun Resources.notice(finished: Finished, report: Report, folder: String?): Notice {
    val plan = finished.plan
    // Left out because that was chosen is not a failure.
    val failed = finished.outcomes.count {
        it !is Outcome.Done && !(it is Outcome.Skipped &&
            (it.reason == SkipReason.EXISTS || it.reason == SkipReason.SAME_ITEM))
    }
    if (report.success || failed == 0) {
        val to = folder != null && (plan.kind == OpKind.COPY || plan.kind == OpKind.MOVE) &&
            finished.outcomes.all { it is Outcome.Done }
        val title = if (to) getString(R.string.notice_to, report.headline, folder) else report.headline
        return Notice(title, null, getString(R.string.notice_done))
    }
    val public = getString(R.string.notice_failed)
    // What needs looking at is not said to have failed.
    val unsure = finished.outcomes.any { it is Outcome.Unconfirmed }
    if (plan.sources.size == 1 || unsure) {
        // The reason goes under the title, not twice.
        val why = mainReason(finished)
        val title = if (why == null) report.headline else report.headline.removeSuffix(". $why")
        return Notice(title, why.takeIf { it != title }, public)
    }
    val title = getString(R.string.notice_some_failed, failed, counted(plan.folders))
    return Notice(title, mainReason(finished) ?: report.headline, public)
}

/** Why most of what failed did, a full disk before anything; null if nothing says. */
private fun Resources.mainReason(finished: Finished): String? {
    val why = when {
        finished.lost != null -> null
        finished.stop == Stop.TIME_LIMIT -> getString(R.string.stopped_time)
        finished.stop == Stop.REFUSED -> getString(R.string.stopped_refused)
        else -> {
            val errors = finished.outcomes.flatMap { outcome ->
                when (outcome) {
                    is Outcome.Failed -> listOf(outcome.error)
                    is Outcome.Partial -> outcome.skipped.filter { it.reason == SkipReason.FAILED }
                        .map { it.error }
                    else -> emptyList()
                }
            }
            val main = if (ENOSPC in errors) ENOSPC
                else errors.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            main?.let { errorText(it) }
        }
    }
    return why?.replaceFirstChar { it.uppercase() }
}
