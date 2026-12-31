package app.blitzfiles.cleanup

import android.content.Context
import android.text.format.Formatter
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.home.Category

/** Whether row [i] is the best of its set of similar photos, which the list puts first. */
fun isBest(listing: Listing, i: Int): Boolean {
    val sets = listing.sets ?: return false
    return listing.category == Category.SIMILAR_PHOTOS && i < sets.size &&
        (i == 0 || sets[i - 1] != sets[i])
}

/** The heading over row [at] of identical or similar files, or null if the row before belongs to its set. */
fun copiesHeading(context: Context, listing: Listing, at: Int): String? {
    val sets = listing.sets ?: return null
    if (at < 0 || at >= sets.size || at > 0 && sets[at - 1] == sets[at]) return null
    var end = at + 1
    while (end < sets.size && sets[end] == sets[at]) end++
    val count = end - at
    if (listing.category == Category.SIMILAR_PHOTOS) {
        return context.resources.getQuantityString(R.plurals.similar_set, count, count)
    }
    val size = Formatter.formatShortFileSize(context, listing.sizes?.get(at) ?: 0)
    return context.resources.getQuantityString(R.plurals.copies_each, count, count, size)
}
