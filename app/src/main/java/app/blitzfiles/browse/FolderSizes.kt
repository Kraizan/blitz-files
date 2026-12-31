package app.blitzfiles.browse

import app.blitzfiles.NativeCore
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList

private const val MOST_KEPT = 50_000
private const val SLASH = '/'.code.toByte()

/**
 * What folders hold, for sorting by size, kept in memory. What may have changed is still shown,
 * and added up again; what has changed is dropped. Keys are [keyOf] a folder's path.
 */
object FolderSizes {
    private class Size(val bytes: Long, var fresh: Boolean)

    /** With hidden files counted, and without. */
    private val kept = arrayOf(HashMap<String, Size>(), HashMap<String, Size>())
    /** Changes, so that what was added up during one isn't taken as current. */
    private var changes = 0

    private fun map(hidden: Boolean) = kept[if (hidden) 1 else 0]

    private fun prefix(dir: ByteArray) = keyOf(dir) + '/'

    private fun name(raw: PackedList, i: Int) =
        String(raw.bytes, raw.start(i), raw.end(i) - raw.start(i), Charsets.ISO_8859_1)

    /**
     * The bytes in each folder of [raw], the listing of [dir], with -1 for what isn't one. Null
     * if any folder's aren't known.
     */
    @Synchronized
    fun of(dir: ByteArray, raw: PackedList, hidden: Boolean): LongArray? {
        val map = map(hidden)
        val prefix = prefix(dir)
        val totals = LongArray(raw.count) { -1 }
        for (i in 0 until raw.count) {
            if (raw.type(i) != PackedList.DIRECTORY) continue
            totals[i] = map[prefix + name(raw, i)]?.bytes ?: return null
        }
        return totals
    }

    /** Whether every folder of [raw] has been added up since the last change that touched it. */
    @Synchronized
    fun fresh(dir: ByteArray, raw: PackedList, hidden: Boolean): Boolean {
        val map = map(hidden)
        val prefix = prefix(dir)
        return (0 until raw.count).all {
            raw.type(it) != PackedList.DIRECTORY || map[prefix + name(raw, it)]?.fresh == true
        }
    }

    /**
     * Adds up the folders of [raw] that aren't [fresh]. Blocking. False if job [job] was
     * cancelled first; what it finished is kept all the same.
     */
    fun addUp(dir: ByteArray, raw: PackedList, hidden: Boolean, job: Int): Boolean {
        val wanted: List<ByteArray>
        val before: Int
        synchronized(this) {
            before = changes
            val map = map(hidden)
            val prefix = prefix(dir)
            wanted = (0 until raw.count)
                .filter {
                    raw.type(it) == PackedList.DIRECTORY && map[prefix + name(raw, it)]?.fresh != true
                }
                .map(raw::entry)
        }
        if (wanted.isEmpty()) return true
        val out = LongArray(wanted.size)
        val listing = packList(wanted, ByteArray(wanted.size) { PackedList.DIRECTORY.toByte() })
        if (NativeCore.folderSizes(dir, listing, hidden, job, out) != 0) return false
        return put(dir, wanted, out, hidden, before == synchronized(this) { changes })
    }

    /** Keeps [bytes] for the folders [names] of [dir]; -1 is one that wasn't finished. */
    @Synchronized
    fun put(
        dir: ByteArray, names: List<ByteArray>, bytes: LongArray, hidden: Boolean,
        current: Boolean = true,
    ): Boolean {
        val map = map(hidden)
        if (map.size + names.size > MOST_KEPT) map.clear()
        val prefix = prefix(dir)
        names.forEachIndexed { i, name ->
            if (bytes[i] >= 0) map[prefix + keyOf(name)] = Size(bytes[i], current)
        }
        return bytes.all { it >= 0 }
    }

    /**
     * The paths in [keys] have changed: what was known of them, and of what was under them, is
     * gone, and the folders that hold them are to be added up again.
     */
    @Synchronized
    fun drop(keys: Set<String>) {
        if (keys.isEmpty()) return
        changes++
        val above = HashSet<String>()
        for (key in keys) {
            var end = key.lastIndexOf('/')
            while (end > 0 && above.add(key.substring(0, end))) end = key.lastIndexOf('/', end - 1)
        }
        for (map in kept) {
            val entries = map.entries.iterator()
            while (entries.hasNext()) {
                val (path, size) = entries.next()
                var end = path.length
                while (end > 0) {
                    if (path.substring(0, end) in keys) break
                    end = path.lastIndexOf('/', end - 1)
                }
                if (end > 0) entries.remove() else if (path in above) size.fresh = false
            }
        }
    }

    /** Something in [dir] is not as it was: it and the folders that hold it are to be read again. */
    @Synchronized
    fun outdated(dir: ByteArray) {
        changes++
        var end = dir.size
        while (end > 0) {
            val key = keyOf(dir.copyOf(end))
            for (map in kept) map[key]?.fresh = false
            do end-- while (end > 0 && dir[end] != SLASH)
        }
    }

    /** Anything may have changed, as while the app was away. */
    @Synchronized
    fun outdatedAll() {
        changes++
        for (map in kept) map.values.forEach { it.fresh = false }
    }

    @Synchronized
    fun clear() {
        changes++
        kept.forEach { it.clear() }
    }
}
