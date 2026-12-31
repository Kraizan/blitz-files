package app.blitzfiles.browse

import app.blitzfiles.NativeCore
import app.blitzfiles.core.ARRANGE_FOLDERS_FIRST
import app.blitzfiles.core.ARRANGE_FOLDER_SIZES
import app.blitzfiles.core.ARRANGE_UNSORTED
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Order
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.keyOf

private const val STAT_CHUNK = 1024
private const val CACHED_ENTRIES = 100_000

/**
 * Puts folder listings in a chosen order. Date and size need a stat for every entry: the engine
 * spreads them over threads, and the last folders' answers are kept, to show again at once and
 * then check.
 */
object Sorting {
    /** [stats] are in name order, like [names]. */
    private class Kept(val names: ByteArray, val stats: LongArray)

    private val kept = LinkedHashMap<String, Kept>(16, 0.75f, true)
    private var entries = 0

    /**
     * The listing of [dir] in [order]. [raw] is it in name order, listed with [flags]. [useKept]
     * accepts stats from before, which sets [Listing.keptStats]. By size, folders go by what
     * [FolderSizes] knows of them; until it knows them all they stay first, by name, and
     * [Listing.sizesPending] is set. Blocking. Null if [cancelled].
     */
    fun arrange(
        dir: ByteArray, raw: PackedList, order: Order, flags: Int, useKept: Boolean,
        /** The listing on screen, whose stats hold for every name that isn't in [touched]. */
        before: Listing? = null, touched: Set<String>? = null,
        cancelled: () -> Boolean,
    ): Listing? {
        if (order.isName || raw.error != 0) return Listing(dir, raw).also { it.order = order }
        var stats = LongArray(0)
        var old = false
        if (order.needsStats) {
            val key = String(dir, Charsets.ISO_8859_1)
            val known = if (useKept) find(key, raw.bytes) else null
            old = known != null
            stats = known?.copyOf() ?: stat(dir, raw, before, touched, cancelled)?.also {
                keep(key, Kept(raw.bytes, it.copyOf()))
            } ?: return null
        }
        if (cancelled()) return null
        var how = if (order.foldersFirst) ARRANGE_FOLDERS_FIRST else 0
        var totals: LongArray? = null
        var pending = false
        if (order.by == SORT_SIZE) {
            val hidden = flags and NativeCore.FLAG_SHOW_HIDDEN != 0
            totals = FolderSizes.of(dir, raw, hidden)
            pending = totals == null || !FolderSizes.fresh(dir, raw, hidden)
            if (totals != null) {
                how = how or ARRANGE_FOLDER_SIZES
                for (i in 0 until raw.count) {
                    if (raw.type(i) == PackedList.DIRECTORY) stats[i * 2] = totals[i]
                }
            }
        }
        val sorted = NativeCore.sortListing(raw.bytes, order.by, order.descending, how, stats)
        return Listing(dir, PackedList(sorted), raw = raw).also {
            it.order = order
            it.flags = flags
            it.keptStats = old
            it.folderTotals = totals != null
            it.sizesPending = pending
            if (order.needsStats) it.setStats(0, stats, it.list.count)
        }
    }

    /** A category's [listing], which is newest first, in [order]. Blocking. */
    fun category(listing: Listing, order: Order): Listing {
        val count = listing.list.count
        val dates = listing.dates
        val sizes = listing.sizes
        val stats = LongArray(count * 2)
        for (i in 0 until count) {
            stats[i * 2] = sizes?.get(i) ?: 0
            stats[i * 2 + 1] = dates?.get(i) ?: 0
        }
        val sorted = NativeCore.sortListing(
            listing.list.bytes, order.by, order.descending, ARRANGE_UNSORTED, stats)
        return Listing(null, PackedList(sorted), category = listing.category).also { made ->
            made.order = order
            made.collection = listing.collection
            made.dates = dates?.let { LongArray(count) { i -> stats[i * 2 + 1] } }
            // Said in the rows only when they are what the list is sorted by.
            if (order.by == SORT_SIZE) made.sizes = LongArray(count) { i -> stats[i * 2] }
        }
    }

    /**
     * The entries of [raw] to be read again: those in [touched], and those [before] has no stats
     * for. The stats of the others are copied into [into].
     */
    fun unread(raw: PackedList, before: Listing, touched: Set<String>, into: LongArray): List<Int> {
        val places = HashMap<String, Int>(before.list.count * 2)
        for (i in 0 until before.list.count) places[keyOf(before.list.entry(i))] = i
        return (0 until raw.count).filter { i ->
            val name = raw.entry(i)
            val at = places[keyOf(name)]
            if (at == null || before.size(at) == Listing.NOT_LOADED ||
                String(name, Charsets.UTF_8) in touched) {
                true
            } else {
                into[i * 2] = before.size(at)
                into[i * 2 + 1] = before.modified(at)
                false
            }
        }
    }

    private fun stat(
        dir: ByteArray, raw: PackedList, before: Listing?, touched: Set<String>?,
        cancelled: () -> Boolean,
    ): LongArray? {
        val all = LongArray(raw.count * 2) { -1 }
        val wanted = if (before == null || touched == null || before.keptStats) null
            else unread(raw, before, touched, all)
        val chunk = LongArray(STAT_CHUNK * 2)
        var next = 0
        while (next < (wanted?.size ?: raw.count)) {
            if (cancelled()) return null
            // A run of neighbours is read in one call.
            val from = wanted?.get(next) ?: next
            var length = if (wanted == null) STAT_CHUNK else 1
            while (wanted != null && length < STAT_CHUNK && next + length < wanted.size &&
                wanted[next + length] == from + length) length++
            val written = NativeCore.statEntries(dir, raw.bytes, from, length, chunk)
            if (written <= 0) break
            chunk.copyInto(all, from * 2, 0, written * 2)
            next += written
        }
        return all
    }

    @Synchronized
    private fun find(key: String, names: ByteArray): LongArray? =
        kept[key]?.takeIf { it.names.contentEquals(names) }?.stats

    @Synchronized
    private fun keep(key: String, next: Kept) {
        kept.put(key, next)?.let { entries -= it.stats.size / 2 }
        entries += next.stats.size / 2
        val eldest = kept.values.iterator()
        while (entries > CACHED_ENTRIES && kept.size > 1) {
            entries -= eldest.next().stats.size / 2
            eldest.remove()
        }
    }
}
