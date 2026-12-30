package app.blitzfiles.cleanup

import android.content.Context
import android.text.format.Formatter
import app.blitzfiles.R
import app.blitzfiles.core.Listing

/** The heading over row [at] of identical files, or null if the row before belongs to its set. */
fun copiesHeading(context: Context, listing: Listing, at: Int): String? {
    val sets = listing.sets ?: return null
    if (at < 0 || at >= sets.size || at > 0 && sets[at - 1] == sets[at]) return null
    var end = at + 1
    while (end < sets.size && sets[end] == sets[at]) end++
    val count = end - at
    val size = Formatter.formatShortFileSize(context, listing.sizes?.get(at) ?: 0)
    return context.resources.getQuantityString(R.plurals.copies_each, count, count, size)
}
