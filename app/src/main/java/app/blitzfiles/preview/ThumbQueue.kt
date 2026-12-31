package app.blitzfiles.preview

import app.blitzfiles.design.Group

/**
 * The pictures waiting to be made, in the order they are wanted. Each owner says what it wants
 * now, which replaces what it wanted before, so what has left its range is dropped. There are two
 * lanes: every want starts in the quick one, and moves to the slow one if it has no ready
 * preview. Not safe for threads by itself.
 */
class ThumbQueue<T : ThumbQueue.Item> {
    open class Item(val key: String) {
        /** On screen now. */
        var visible = true
        var slow = false
        /** A soft picture of it is already up. */
        var shown = false
        /** Has a lane of its own: a slow PDF must not hold up photos and videos. */
        var pdf = false
        var running = false
    }

    private class Group<T>(val owner: Any, val items: ArrayList<T>)

    private val groups = ArrayList<Group<T>>()

    /** Nothing is scrolling, so the slow lane may also make what is only ahead. */
    var idle = true

    /**
     * [owner] wants [wants], most wanted first; with [first], before what anyone else wants. A
     * want it already had is kept as it was. Returns those being made that it no longer wants.
     */
    fun replace(owner: Any, wants: List<T>, first: Boolean): List<T> {
        val at = groups.indexOfFirst { it.owner === owner }
        val old = if (at < 0) HashMap() else
            groups.removeAt(at).items.associateByTo(HashMap()) { it.key }
        val items = ArrayList<T>(wants.size)
        for (want in wants) {
            val had = old.remove(want.key)
            had?.visible = want.visible
            items.add(had ?: want)
        }
        if (items.isNotEmpty()) groups.add(if (first) 0 else groups.size, Group(owner, items))
        return old.values.filter { it.running }
    }

    /**
     * The next for the quick lane or the slow one, now marked as being made. The slow lane makes
     * the blank cells on screen, then betters the soft ones there, and only then looks ahead.
     */
    fun take(slow: Boolean, pdf: Boolean = false): T? {
        var best: T? = null
        var bestRank = Int.MAX_VALUE
        for (group in groups) {
            for (item in group.items) {
                if (item.running || item.pdf != pdf || !pdf && item.slow != slow ||
                    (slow || pdf) && !item.visible && !idle) continue
                val rank = if (!slow) 0
                    else (if (item.visible) 0 else 2) + (if (item.shown) 1 else 0)
                if (rank >= bestRank) continue
                best = item
                bestRank = rank
            }
        }
        best?.running = true
        return best
    }

    /** Forgets all that is only ahead, as when nothing is seen. Returns those being made. */
    fun dropHidden(): List<T> {
        val dropped = ArrayList<T>()
        for (group in groups) {
            group.items.removeAll { item ->
                if (!item.visible && item.running) dropped.add(item)
                !item.visible
            }
        }
        groups.removeAll { it.items.isEmpty() }
        return dropped
    }

    /** [item], taken from the quick lane, has to be made by the slow one. */
    fun toSlow(item: T) {
        item.slow = true
        item.running = false
    }

    /** Whether [item] is still wanted. */
    fun has(item: T) = groups.any { group -> group.items.any { it === item } }

    /** [item] is made. False if it was no longer wanted. */
    fun done(item: T): Boolean {
        for ((i, group) in groups.withIndex()) {
            val at = group.items.indexOfFirst { it === item }
            if (at < 0) continue
            group.items.removeAt(at)
            if (group.items.isEmpty()) groups.removeAt(i)
            return true
        }
        return false
    }
}
