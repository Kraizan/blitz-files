package app.blitzfiles.search

import app.blitzfiles.R

/** A chip of the row above the search field: what it says, and what a tap leaves. */
data class RowChip(
    /** Its words, by resource, or 0 for [name]. */
    val label: Int,
    val name: String?,
    val icon: Int?,
    val on: Boolean,
    val next: SearchFilters,
)

/**
 * The chips that would stand in the row, in order: first what is on that isn't a quick kind, so
 * that it is in sight and a tap turns it off, then the quick kinds. The row shows as many from
 * the start as fit. [volumeName] is a card's or drive's name by its root.
 */
fun rowChips(
    filters: SearchFilters, collectionName: (String) -> String = { it },
    volumeName: (String) -> String,
): List<RowChip> {
    val chips = ArrayList<RowChip>()
    fun on(label: Int, next: SearchFilters, icon: Int? = null, name: String? = null) =
        chips.add(RowChip(label, name, icon, true, next))
    filters.collection?.let {
        on(0, filters.copy(collection = null), name = collectionName(it))
    }
    for (kind in Kind.entries) {
        if (kind !in QUICK_KINDS && filters.has(kind)) on(kind.label, filters.toggle(kind), kind.icon)
    }
    // Only a filter that narrows: a custom range still being typed is none.
    fun counts(without: SearchFilters) = without.count < filters.count
    val undated = filters.withDate(DateChoice.ANY)
    if (counts(undated)) {
        val label = if (filters.date == DateChoice.CUSTOM) R.string.custom_dates else filters.date.label
        on(label, undated)
    }
    val unsized = filters.withSize(SizeChoice.ANY)
    if (counts(unsized)) {
        val label = if (filters.size == SizeChoice.CUSTOM) R.string.custom_size else filters.size.label
        on(label, unsized)
    }
    for (source in SourceFolder.entries) {
        if (filters.has(source)) on(source.label, filters.toggle(source))
    }
    for (root in filters.volumes) {
        on(0, filters.toggleVolume(root), name = volumeName(root))
    }
    filters.folder?.let { on(0, filters.copy(folder = null), name = it.substringAfterLast('/')) }
    for (kind in QUICK_KINDS) {
        chips.add(RowChip(kind.label, null, kind.icon, filters.has(kind), filters.toggle(kind)))
    }
    return chips
}

/**
 * How many of the chips, [widths] wide in order, fit in [room] after [used] with [gap] before
 * each. It stops at the first that doesn't: none is cut and none is passed over.
 */
fun fitting(widths: IntArray, room: Int, used: Int, gap: Int): Int {
    var filled = used
    for (i in widths.indices) {
        filled += gap + widths[i]
        if (filled > room) return i
    }
    return widths.size
}

/**
 * [widths] made wider in equal shares, so that with [used] before them and [gap] before each they
 * fill [room]. As they are where that would take more than [most] each.
 */
fun stretched(widths: IntArray, room: Int, used: Int, gap: Int, most: Int): IntArray {
    val spare = room - used - widths.sum() - gap * widths.size
    if (widths.isEmpty() || spare <= 0 || spare > most * widths.size) return widths
    return IntArray(widths.size) {
        widths[it] + spare * (it + 1) / widths.size - spare * it / widths.size
    }
}
