package app.blitzfiles.browse

import app.blitzfiles.NativeCore
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Order
import app.blitzfiles.core.PackedList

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
     * The listing of [dir] in [order]. [raw] is it in name order. [useKept] accepts stats from
     * before, which sets [Listing.keptStats]. Blocking. Null if [cancelled].
     */
    fun arrange(
        dir: ByteArray, raw: PackedList, order: Order, useKept: Boolean, cancelled: () -> Boolean,
    ): Listing? {
        if (order.isName || raw.error != 0) return Listing(dir, raw).also { it.order = order }
        var stats = LongArray(0)
        var old = false
        if (order.needsStats) {
            val key = String(dir, Charsets.ISO_8859_1)
            val known = if (useKept) find(key, raw.bytes) else null
            old = known != null
            stats = known?.copyOf() ?: statAll(dir, raw, cancelled)?.also {
                keep(key, Kept(raw.bytes, it.copyOf()))
            } ?: return null
        }
        if (cancelled()) return null
        val sorted = NativeCore.sortListing(raw.bytes, order.by, order.descending, stats)
        return Listing(dir, PackedList(sorted), raw = raw).also {
            it.order = order
            it.keptStats = old
            if (order.needsStats) it.setStats(0, stats, it.list.count)
        }
    }

    private fun statAll(dir: ByteArray, raw: PackedList, cancelled: () -> Boolean): LongArray? {
        val all = LongArray(raw.count * 2) { -1 }
        val chunk = LongArray(STAT_CHUNK * 2)
        var from = 0
        while (from < raw.count) {
            if (cancelled()) return null
            val written = NativeCore.statEntries(dir, raw.bytes, from, STAT_CHUNK, chunk)
            if (written <= 0) break
            chunk.copyInto(all, from * 2, 0, written * 2)
            from += written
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
