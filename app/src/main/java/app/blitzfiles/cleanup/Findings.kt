package app.blitzfiles.cleanup

import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.parentPath
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One file a scan found. [set] numbers the identical files it is one of. */
class Item(val path: ByteArray, val size: Long, val time: Long, val set: Int = 0)

enum class Section { DUPLICATES, LARGE, OLD_DOWNLOADS, APKS }

/** What a scan found, less what has since left its place. Main thread only. Needs no Android. */
class Findings {
    private val found = HashMap<Section, List<Item>>()
    private val sizes = HashMap<String, Long>()
    /** Paths, of files or folders, that are no longer where they were. */
    private val gone = HashSet<String>()

    @Synchronized
    fun put(section: Section, items: List<Item>) {
        found[section] = items
        for (item in items) sizes[keyOf(item.path)] = item.size
    }

    @Synchronized
    fun has(section: Section) = section in found

    /** The bytes of the file at [path], or 0 if no scan found it. */
    @Synchronized
    fun sizeOf(path: ByteArray) = sizes[keyOf(path)] ?: 0

    @Synchronized
    fun drop(paths: Collection<String>) {
        gone.addAll(paths)
    }

    /** Takes back what was dropped. Whether anything was. */
    @Synchronized
    fun restore(paths: Collection<String>): Boolean = gone.removeAll(paths.toSet())

    private fun left(item: Item): Boolean {
        if (gone.isEmpty()) return true
        var at = item.path
        while (at.isNotEmpty()) {
            if (keyOf(at) in gone) return false
            at = parentPath(at)
        }
        return true
    }

    /** The files of [section] still there; a set with one file left is no longer a duplicate. */
    @Synchronized
    fun items(section: Section): List<Item> {
        val there = found[section].orEmpty().filter(::left)
        if (section != Section.DUPLICATES) return there
        val counts = HashMap<Int, Int>()
        for (item in there) counts[item.set] = (counts[item.set] ?: 0) + 1
        return there.filter { counts.getValue(it.set) > 1 }
    }

    /** What deleting would give back: of identical files, all but the newest of each set. */
    private fun spare(section: Section): List<Item> {
        val items = items(section)
        if (section != Section.DUPLICATES) return items
        return items.filterIndexed { i, item -> i > 0 && items[i - 1].set == item.set }
    }

    fun bytes(section: Section) = spare(section).sumOf { it.size }

    fun count(section: Section) = items(section).size

    /** What all sections and the bin's [bin] bytes come to, each file counted once. */
    fun total(bin: Long): Long {
        val counted = HashSet<String>()
        var total = maxOf(0L, bin)
        for (section in Section.entries) {
            for (item in spare(section)) if (counted.add(keyOf(item.path))) total += item.size
        }
        return total
    }

    companion object {
        /** Reads [sections] sections, as native/src/cleanup.rs writes them. */
        fun read(data: ByteArray, sections: Int): List<List<Item>> {
            val from = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            return List(sections) {
                val list = PackedList(ByteArray(from.int).also { from.get(it) })
                List(list.count) { i -> Item(list.entry(i), from.long, from.long, from.int) }
            }
        }
    }
}
