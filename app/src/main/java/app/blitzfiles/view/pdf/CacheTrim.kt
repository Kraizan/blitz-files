package app.blitzfiles.view.pdf

/** Which files to delete to bring a cache within its size. Plain maths. */
object CacheTrim {
    class Entry(val name: String, val bytes: Long, val modified: Long)

    /** The oldest first, until what is left is no more than [most] bytes. */
    fun excess(entries: List<Entry>, most: Long): List<String> {
        var total = entries.sumOf { it.bytes }
        val out = ArrayList<String>()
        for (entry in entries.sortedBy { it.modified }) {
            if (total <= most) break
            out.add(entry.name)
            total -= entry.bytes
        }
        return out
    }
}
