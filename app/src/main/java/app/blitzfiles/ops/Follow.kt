package app.blitzfiles.ops

/**
 * Tells what is kept by path of an operation of the app's own that has ended: [moved] of renames
 * and moves, [binned] of what went to the recycle bin or came back. Whether either changed
 * anything.
 */
fun followOperation(
    plan: Plan, outcomes: List<Outcome>,
    moved: (from: ByteArray, to: ByteArray) -> Boolean,
    binned: (path: ByteArray, inBin: Boolean) -> Boolean,
): Boolean {
    var changed = false
    outcomes.forEachIndexed { i, outcome ->
        if (outcome !is Outcome.Done) return@forEachIndexed
        val did = when (plan.kind) {
            OpKind.MOVE, OpKind.RENAME, OpKind.PUT_BACK -> moved(plan.sources[i], outcome.path)
            OpKind.TRASH -> binned(plan.sources[i], true)
            OpKind.RESTORE -> binned(outcome.path, false)
            else -> false
        }
        changed = changed || did
    }
    return changed
}
