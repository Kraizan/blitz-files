package app.blitzfiles.ops

/** Where the entry with [key] is now, trying [at] first. -1 if the list no longer has it. */
fun positionOf(key: String, at: Int, count: Int, keyAt: (Int) -> String): Int {
    if (at in 0 until count && keyAt(at) == key) return at
    for (i in 0 until count) if (keyAt(i) == key) return i
    return -1
}

/**
 * The decisions of a long press that may become a range, apart from Android. The range starts only
 * once the finger itself, in screen coordinates, has moved more than [slop] from where it was when
 * the long press fired; a list that moves under a still finger selects nothing. Its anchor is a
 * file's key, not a position.
 */
class RangeGesture(private val slop: Float) {
    private var anchor: String? = null
    private var anchorAt = 0
    private var startX = 0f
    private var startY = 0f
    private var moved = false
    /** What the range covers, and whether each was selected before it did. */
    private val covered = HashMap<String, Boolean>()

    val active get() = anchor != null

    /** The long press on the entry [key], at [at], fired with the finger at [x], [y]. */
    fun begin(key: String, at: Int, x: Float, y: Float) {
        anchor = key
        anchorAt = at
        startX = x
        startY = y
        moved = false
        covered.clear()
        covered[key] = true
    }

    /** The finger is at [x], [y]. True if the range should now follow it. */
    fun move(x: Float, y: Float): Boolean {
        if (!active) return false
        if (!moved && kotlin.math.hypot(x - startX, y - startY) > slop) moved = true
        return moved
    }

    /**
     * Stretches the range from the anchor to the entry at [to], in the list as it is now. Returns
     * whether anything was selected or deselected.
     */
    fun reach(
        to: Int, count: Int, keyAt: (Int) -> String, selected: (Int) -> Boolean,
        select: (Int) -> Unit, deselect: (String) -> Unit,
    ): Boolean {
        val key = anchor ?: return false
        if (!moved || to !in 0 until count) return false
        val from = positionOf(key, anchorAt, count, keyAt)
        if (from < 0) return false
        anchorAt = from
        var changed = false
        val range = HashSet<String>()
        for (i in minOf(from, to)..maxOf(from, to)) {
            val entry = keyAt(i)
            range.add(entry)
            if (entry in covered) continue
            val before = selected(i)
            covered[entry] = before
            if (!before) {
                select(i)
                changed = true
            }
        }
        // What the range has drawn back from is as it was before.
        val left = covered.entries.iterator()
        while (left.hasNext()) {
            val (entry, before) = left.next()
            if (entry in range) continue
            left.remove()
            if (!before) {
                deselect(entry)
                changed = true
            }
        }
        return changed
    }

    fun end() {
        anchor = null
        covered.clear()
    }
}
