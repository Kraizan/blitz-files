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

/** The line of a result's file that has the word, and where in it the word is. */
class Line(val page: Int, val text: String, val from: Int, val to: Int)

/**
 * The results from [from] on, which were found by what is inside them: for each, the page the
 * word is first on, and the word.
 */
class Inside(val from: Int, val pages: IntArray, val terms: List<String>) {
    /** The line each row shows, read once the row is on screen. Main thread writes. */
    val lines = java.util.concurrent.atomic.AtomicReferenceArray<Line>(pages.size)

    /** Without the entries that aren't in [kept], positions in the whole list, in order. */
    fun keeping(kept: List<Int>): Inside? {
        val left = kept.filter { it >= from }
        if (left.isEmpty()) return null
        return Inside(kept.size - left.size, IntArray(left.size) { pages[left[it] - from] },
            left.map { terms[it - from] }).also { made ->
            left.forEachIndexed { i, old -> made.lines.set(i, lines.get(old - from)) }
        }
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
    /** Sorted by size: the folders' stats hold what is in them, which their rows say. */
    var folderTotals = false
    /** Sorted by size, with totals still to be added up or checked. */
    var sizesPending = false
    /** In search results, where what the exact search didn't find begins, or -1. */
    var extraFrom = -1
    /** Where the similar names begin, or -1. */
    var similarFrom = -1
    /** The results found by what is inside the files, from their first on; null without any. */
    var inside: Inside? = null
    /** For a collection's list: where it is, which [category] alone doesn't say. */
    var collection: ByteArray? = null
    /** For a "More like this" list. */
    var alike: app.blitzfiles.similar.Alike? = null
    /** Search results that stopped at their limit: there may be more to load. */
    var more = false

    /** Whether result [i] came from the second look, after the exact search. */
    fun isExtra(i: Int) = extraFrom >= 0 && i >= extraFrom && !isInside(i)

    fun isInside(i: Int) = inside?.let { i >= it.from } == true

    /** Whether result [i] only looks like what was typed. */
    fun isSimilar(i: Int) = similarFrom >= 0 && i >= similarFrom && !isInside(i)

    /** For identical files: the number of the set each entry is in. */
    var sets: IntArray? = null

    val isResults get() = dir == null && category == null

    /** Where this is, for navigation. Null for search results. */
    val place: ByteArray? get() = dir ?: collection ?: alike?.place ?: category?.place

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
            made.collection = collection
            made.alike = alike
            made.order = order
            made.inside = inside?.keeping(kept)
            made.more = more
            if (extraFrom >= 0) made.extraFrom = kept.count { it < extraFrom }
            if (similarFrom >= 0) {
                made.similarFrom = kept.count { it < similarFrom }.takeIf { it < kept.size } ?: -1
            }
            made.dates = dates?.let { old -> LongArray(kept.size) { old[kept[it]] } }
            made.sizes = sizes?.let { old -> LongArray(kept.size) { old[kept[it]] } }
                made.sets = sets?.let { old -> IntArray(kept.size) { old[kept[it]] } }
        }
    }

    /** The same entries, with what was read beside them; loaded stats aside. */
    fun sameEntries(other: Listing) = list.bytes.contentEquals(other.list.bytes) &&
        dates.contentEquals(other.dates) && sizes.contentEquals(other.sizes) &&
        extraFrom == other.extraFrom && similarFrom == other.similarFrom &&
        inside?.from == other.inside?.from

    /** Whether this begins with all of [old], in its order. */
    fun startsWith(old: Listing) = list.count >= old.list.count &&
        (0 until old.list.count).all { list.sameEntry(it, old.list, it) }

    /** Leaves only the rows [first] to [last] loaded, so that the others are read again. */
    fun forgetOutside(first: Int, last: Int) {
        val all = stats ?: return
        all.fill(NOT_LOADED, 0, (first * 2).coerceIn(0, all.size))
        all.fill(NOT_LOADED, ((last + 1) * 2).coerceIn(0, all.size), all.size)
    }

    /** Takes what [old] had loaded for the paths that both have, wherever they now stand. */
    fun carryByPath(old: Listing) {
        if (old.stats == null) return
        val loaded = HashMap<String, Int>()
        for (i in 0 until old.list.count) {
            if (old.size(i) != NOT_LOADED) loaded[keyOf(old.path(i))] = i
        }
        if (loaded.isEmpty()) return
        val values = LongArray(2)
        for (i in 0 until list.count) {
            val at = loaded[keyOf(path(i))] ?: continue
            values[0] = old.size(at)
            values[1] = old.modified(at)
            setStats(i, values, 1)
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
