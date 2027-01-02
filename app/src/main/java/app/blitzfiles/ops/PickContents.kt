package app.blitzfiles.ops

// What a pick holds, item by item. Nothing here needs Android, so that it can be tested.

/** How many items are being placed: what was chosen inside an archive, if anything was. */
val Pick.count get() = if (inner.isEmpty()) sources.size else inner.size

private fun <T> List<T>.without(at: Int) =
    if (isEmpty()) this else ArrayList<T>(this).also { it.removeAt(at) }

/** The pick with the item at [at] left out, or null if that was the last. */
fun Pick.without(at: Int): Pick? {
    if (count <= 1) return null
    // An empty [Pick.inner] means the whole archive, so it is never left empty here.
    return if (inner.isNotEmpty()) {
        Pick(kind, sources, names, folders, places, held, inner.without(at), secret,
            innerFolders.without(at), saving)
    } else {
        Pick(kind, sources.without(at), names.without(at), folders.without(at), places.without(at),
            held.without(at), inner, secret, innerFolders, saving)
    }
}

/**
 * The items left in a list of [count], each known by where it was at the start, and what is known
 * of their sizes.
 */
class PickSizes(count: Int) {
    private val left = ArrayList<Int>(count).apply { for (i in 0 until count) add(i) }
    private val bytes = LongArray(count) { -1 }

    val size get() = left.size

    /** Where the item now at [at] was at the start. */
    fun item(at: Int) = left[at]

    fun removeAt(at: Int) {
        left.removeAt(at)
    }

    fun set(item: Int, size: Long) {
        bytes[item] = size
    }

    /** Negative if not known. */
    fun of(item: Int) = bytes[item]

    /** The bytes of all that are left, or -1 while any of them isn't known. */
    fun total(): Long {
        var sum = 0L
        for (i in left) {
            if (bytes[i] < 0) return -1
            sum += bytes[i]
        }
        return sum
    }
}
