package app.blitzfiles.core

import app.blitzfiles.browse.Part
import app.blitzfiles.browse.RowText
import app.blitzfiles.home.Category
import app.blitzfiles.ops.EIO
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReferenceArray

private const val ROW_SLOTS = 128

/** A read-only view of the packed list format in DESIGN.md. Nothing is copied or cached per entry. */
class PackedList(val bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val header = if (bytes.size >= 4) buffer.getInt(0) else -EIO
    private val valid = header >= 0 && bytes.size >= 8 + header * 5L

    /** Positive errno, or 0. */
    val error = if (valid) 0 else if (header < 0) -header else EIO
    val count = if (valid) header else 0
    private val blob = 8 + count * 5

    /** Index into [bytes] of the first byte of entry [i]. */
    fun start(i: Int) = blob + buffer.getInt(4 + i * 4)

    /** Index into [bytes] just past entry [i]. */
    fun end(i: Int) = blob + buffer.getInt(8 + i * 4)

    fun type(i: Int): Int = bytes[4 + (count + 1) * 4 + i].toInt()

    fun entry(i: Int): ByteArray = bytes.copyOfRange(start(i), end(i))

    /** Whether entry [i] has the name and type of entry [j] of [other]. Copies nothing. */
    fun sameEntry(i: Int, other: PackedList, j: Int): Boolean {
        val from = start(i)
        val shift = other.start(j) - from
        var at = end(i)
        if (at - from != other.end(j) - other.start(j) || type(i) != other.type(j)) return false
        // Backwards, because camera and messaging names share long beginnings.
        while (--at >= from) if (bytes[at] != other.bytes[at + shift]) return false
        return true
    }

    companion object {
        const val DIRECTORY = 1
    }
}

/**
 * One thing the list can show: a folder's listing ([dir] set), or full paths, which are a
 * [category] or else search results.
 */
class Listing(
    val dir: ByteArray?,
    val list: PackedList,
    /** The lowercased words searched for, which rows underline. */
    val words: List<String> = emptyList(),
    val category: Category? = null,
    /** A folder's entries in name order, which [list] has in [order]. */
    val raw: PackedList = list,
) {
    /** Set if this is a folder of a ZIP file: [dir] is then the archive's path and the folder's. */
    var archive: app.blitzfiles.archive.Archived? = null

    /** A folder's shares by kind, once added up. */
    var parts: List<Part>? = null

    /** Set before the list is shown, like [flags] and [grid]. */
    var order = Order.NAME
    /** What [raw] was listed with. */
    var flags = 0
    @Volatile
    var grid = false
    /** The stats came from an earlier visit, and haven't been checked. */
    var keptStats = false
    /** When each entry of a category was added, in seconds. */
    var dates: LongArray? = null
    /** Each entry's size as the query that sorted by it read it, for the rows to say. */
    var sizes: LongArray? = null
    /** In search results, where what the exact search didn't find begins, or -1. */
    var extraFrom = -1
    /** Where the similar names begin, or -1. */
    var similarFrom = -1

    /** Whether result [i] came from the second look, after the exact search. */
    fun isExtra(i: Int) = extraFrom >= 0 && i >= extraFrom

    /** For identical files: the number of the set each entry is in. */
    var sets: IntArray? = null

    val isResults get() = dir == null && category == null

    /** Where this is, for navigation. Null for search results. */
    val place: ByteArray? get() = dir ?: category?.place

    /** (size, mtime) pairs, filled in as rows become visible. */
    @Volatile
    private var stats: LongArray? = null

    /** How long the folder took to open, or negative if it wasn't opened by a tap. Main thread. */
    var openMs = -1

    /** Laid-out rows near the screen, by position. Filled from several threads. */
    private val rows = AtomicReferenceArray<RowText>(ROW_SLOTS)

    fun row(i: Int): RowText? = rows.get(i % ROW_SLOTS)?.takeIf { it.position == i }

    fun store(row: RowText) = rows.set(row.position % ROW_SLOTS, row)

    fun path(i: Int): ByteArray {
        val folder = dir ?: return list.entry(i)
        return folder + '/'.code.toByte() + list.entry(i)
    }

    /** Where the entry at [path] is, or -1. */
    fun indexOf(path: ByteArray): Int =
        (0 until list.count).firstOrNull { path(it).contentEquals(path) } ?: -1

    fun size(i: Int): Long = stats?.get(i * 2) ?: NOT_LOADED

    fun modified(i: Int): Long = stats?.get(i * 2 + 1) ?: NOT_LOADED

    fun setStats(from: Int, values: LongArray, written: Int) {
        val all = stats ?: LongArray(list.count * 2) { NOT_LOADED }
        values.copyInto(all, from * 2, 0, written * 2)
        stats = all
    }

    /** Every entry was stat'ed to sort it. */
    val hasAllStats get() = archive != null || dir != null && order.needsStats

    fun sameAs(other: Listing) =
        list.bytes.contentEquals(other.list.bytes) && stats.contentEquals(other.stats) &&
            sizes.contentEquals(other.sizes)

    /** Drops what was loaded for the paths in [keys], so that it is read again. */
    fun forget(keys: Set<String>) {
        val all = stats ?: return
        if (keys.isEmpty()) return
        for (i in 0 until list.count) {
            if (keyOf(path(i)) in keys) all.fill(NOT_LOADED, i * 2, i * 2 + 2)
        }
    }

    /** A category or search results without the paths in [keys], or null if it has none. */
    fun without(keys: Set<String>): Listing? {
        var kept = (0 until list.count).filter { keyOf(path(it)) !in keys }
        if (kept.size == list.count) return null
        // A file left without its twin is no duplicate.
        sets?.let { old ->
            val left = kept.groupingBy { old[it] }.eachCount()
            kept = kept.filter { left.getValue(old[it]) > 1 }
        }
        val next = PackedList(packList(kept.map(list::entry),
            ByteArray(kept.size) { list.type(kept[it]).toByte() }))
        return Listing(dir, next, words, category).also { made ->
            made.grid = grid
            if (extraFrom >= 0) made.extraFrom = kept.count { it < extraFrom }
            if (similarFrom >= 0) {
                made.similarFrom = kept.count { it < similarFrom }.takeIf { it < kept.size } ?: -1
            }
            made.dates = dates?.let { old -> LongArray(kept.size) { old[kept[it]] } }
        made.sizes = sizes?.let { old -> LongArray(kept.size) { old[kept[it]] } }
        made.sets = sets?.let { old -> IntArray(kept.size) { old[kept[it]] } }
        }
    }

    /** Keeps what [old] had loaded for the rows both lists start and end with. */
    fun carryStats(old: Listing) {
        val loaded = old.stats ?: return
        val shared = minOf(list.count, old.list.count)
        var head = 0
        while (head < shared && list.sameEntry(head, old.list, head)) head++
        var tail = 0
        while (tail < shared - head &&
            list.sameEntry(list.count - 1 - tail, old.list, old.list.count - 1 - tail)) tail++
        val all = LongArray(list.count * 2) { NOT_LOADED }
        loaded.copyInto(all, 0, 0, head * 2)
        loaded.copyInto(all, (list.count - tail) * 2, (old.list.count - tail) * 2, old.list.count * 2)
        stats = all
    }

    companion object {
        const val NOT_LOADED = Long.MIN_VALUE
    }
}
