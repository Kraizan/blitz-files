package app.blitzfiles.core

import app.blitzfiles.NativeCore

/**
 * Something kept by its path, as a favourite or a file of a collection is, which the app's own
 * moves and renames carry along.
 */
interface Kept<T : Kept<T>> {
    val path: ByteArray
    /** Whether it was there when last looked at. A missing one is kept, and not shown. */
    val present: Boolean
    /** This at [next], where it is now known to be. */
    fun movedTo(next: ByteArray): T
    fun there(now: Boolean): T
}

/** [from] is now at [to]: it, and whatever was inside it, keeps its place here. */
fun <T : Kept<T>> MutableList<T>.moved(from: ByteArray, to: ByteArray): Boolean {
    var changed = false
    for (i in indices) {
        val entry = this[i]
        if (!isWithin(entry.path, from)) continue
        this[i] = entry.movedTo(to + entry.path.copyOfRange(from.size, entry.path.size))
        changed = true
    }
    return changed
}

/** Marks each entry as [there] says, asked in order. */
fun <T : Kept<T>> MutableList<T>.mark(there: (T) -> Boolean): Boolean {
    var changed = false
    for (i in indices) {
        val entry = this[i]
        val now = there(entry)
        if (now == entry.present) continue
        this[i] = entry.there(now)
        changed = true
    }
    return changed
}

/**
 * A (size, mtime seconds) pair for each of [paths], both -1 for one that isn't there; null if
 * storage couldn't be asked. Blocking.
 */
fun statPaths(paths: List<ByteArray>): LongArray? {
    val values = LongArray(paths.size * 2) { -1 }
    if (paths.isEmpty()) return values
    val root = storageRootPath().toByteArray()
    val read = NativeCore.statEntries(root, packList(paths), 0, paths.size, values)
    return values.takeIf { read >= paths.size }
}

/** Whether pair [i] of what [statPaths] gave is of something that is there. */
fun LongArray.found(i: Int) = this[i * 2] >= 0 || this[i * 2 + 1] >= 0
