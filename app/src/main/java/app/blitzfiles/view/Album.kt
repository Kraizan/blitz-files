package app.blitzfiles.view

/**
 * The photos being looked through, in the order the list they were opened from shows them, and
 * which one is on show. Nothing here needs Android.
 */
class Album(paths: List<String>, at: Int) {
    private val paths = ArrayList(paths)
    var index = at
        private set
    /** Taken out by a delete, with where they were, for Undo to put back. */
    private val removed = HashMap<String, Int>()

    val count get() = paths.size
    val current get() = paths[index]

    fun at(offset: Int): String? = paths.getOrNull(index + offset)

    fun move(by: Int) {
        index = (index + by).coerceIn(0, paths.lastIndex)
    }

    /** The whole list, once it has been worked out: the photo on show stays on show. */
    fun fill(all: List<String>) {
        val shown = current
        val at = all.indexOf(shown)
        if (at < 0) return
        paths.clear()
        paths.addAll(all)
        index = at
    }

    /**
     * [path] is gone. False if it was the photo on show and there is none after it: nothing to
     * go on to.
     */
    fun remove(path: String): Boolean {
        val at = paths.indexOf(path)
        if (at < 0) return true
        if (at == index && at == paths.lastIndex) return false
        paths.removeAt(at)
        removed[path] = at
        if (at < index) index--
        return true
    }

    /** [path] is back: it takes its place again, and is shown. False if it wasn't taken out. */
    fun restore(path: String): Boolean {
        val at = removed.remove(path) ?: return false
        index = minOf(at, paths.size)
        paths.add(index, path)
        return true
    }
}

/**
 * The offsets from the photo on show that are wanted decoded, most wanted first: itself, then
 * the one in the direction last gone, then the other.
 */
fun wantedOffsets(index: Int, count: Int, forwards: Boolean): IntArray {
    val ahead = if (forwards) 1 else -1
    return intArrayOf(0, ahead, -ahead).filter { index + it in 0 until count }.toIntArray()
}

/**
 * Which of [wanted], most wanted first, to decode next, or null. The first comes before any
 * other starts: its neighbours wait for it. What is no longer wanted is never asked for.
 */
fun <T> nextToLoad(wanted: List<T>, done: (T) -> Boolean, busy: (T) -> Boolean): T? {
    val first = wanted.firstOrNull() ?: return null
    if (!done(first)) return first.takeUnless(busy)
    return wanted.firstOrNull { !done(it) && !busy(it) }
}
