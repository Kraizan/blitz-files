package app.blitzfiles.cleanup

import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.parentPath
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One file a scan found. [set] numbers the identical files it is one of. */
class Item(val path: ByteArray, val size: Long, val time: Long, val set: Int = 0)

/** Whether two lists say the same of the same files, in one order. */
fun sameItems(a: List<Item>, b: List<Item>) = a.size == b.size && a.indices.all {
    a[it].size == b[it].size && a[it].time == b[it].time && a[it].set == b[it].set &&
        a[it].path.contentEquals(b[it].path)
}

enum class Section(
    /** Its files stand in sets, of which the first is the one to keep. */
    val inSets: Boolean = false,
) { DUPLICATES(true), SIMILAR(true), LARGE, OLD_DOWNLOADS, APKS, OLD_FILES }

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

    /** The same files for another visit, with nothing taken as gone. */
    @Synchronized
    fun copy() = Findings().also { to -> found.forEach(to::put) }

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

    /** All that was found for [section], whether or not it is still in its place. */
    @Synchronized
    fun all(section: Section) = found[section].orEmpty()

    /** Whether [item] has not been taken from its place. */
    @Synchronized
    fun stays(item: Item) = left(item)

    /** The files of [section] still there; a set with one file left is no set. */
    @Synchronized
    fun items(section: Section): List<Item> {
        val there = found[section].orEmpty().filter(::left)
        if (!section.inSets) return there
        val counts = HashMap<Int, Int>()
        for (item in there) counts[item.set] = (counts[item.set] ?: 0) + 1
        return there.filter { counts.getValue(it.set) > 1 }
    }

    /** What deleting would give back: of files in sets, all but the first of each. */
    private fun spare(section: Section): List<Item> {
        val items = items(section)
        if (!section.inSets) return items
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
        /**
         * The sets of which [chosen] takes every file that is [there], as the first such file of
         * each: the one to keep. [members] lists the sets one after another, best first.
         */
        fun wholeSets(
            members: List<Item>, chosen: Set<String>, there: (Item) -> Boolean,
        ): List<Item> = members.groupBy { it.set }.values.mapNotNull { set ->
            val left = set.filter(there)
            left.firstOrNull()?.takeIf { left.all { keyOf(it.path) in chosen } }
        }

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
