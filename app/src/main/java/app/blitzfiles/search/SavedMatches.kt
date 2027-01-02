package app.blitzfiles.search

import android.content.Context
import app.blitzfiles.NativeCore
import app.blitzfiles.collections.Collections
import app.blitzfiles.collections.Doomed
import app.blitzfiles.collections.MOST_MEMBERS
import app.blitzfiles.collections.SavedSearch
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.storageRootPath
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * All that [saved] finds by name and filters, as the search screen would. Similar names and what
 * is inside PDFs are left out: this is for deleting, where a near match is no match. Null if there
 * are more than a collection holds. The index must be ready. Blocking.
 */
fun savedMatches(context: Context, saved: SavedSearch): List<Doomed>? {
    val filters = SearchFilters.restore(saved.filters)
    // Nothing asked for would match every file there is.
    if (saved.query.isBlank() && !filters.active) return emptyList()
    Volumes.await()
    val query = saved.query.toByteArray()
    val limit = MOST_MEMBERS + 1
    // No search is newer than this one, so that none cancels it.
    val ticket = Int.MAX_VALUE
    val packed = if (!filters.active && filters.order == ResultOrder.BEST) {
        NativeCore.indexSearch(query, limit, ticket)
    } else {
        val members = filters.collection?.let { id ->
            Collections.read(context) { list ->
                list.get(id)?.members?.filter { it.present }?.map { it.path }
            }
        }
        val roots = listOf(storageRootPath()) + Volumes.list.map { it.path }
        NativeCore.indexSearchFiltered(query, limit, ticket, filters.types,
            filters.paths(roots, members.orEmpty()),
            filters.bounds(LocalDate.now(), ZoneId.systemDefault(),
                WeekFields.of(Locale.getDefault()).firstDayOfWeek),
            filters.order.ordinal, Prefs.hidden(context))
    }
    val hits = PackedList(packed)
    if (hits.error != 0 || hits.count > MOST_MEMBERS) return null
    return (0 until hits.count).map {
        Doomed(hits.entry(it), hits.type(it) == PackedList.DIRECTORY)
    }
}
