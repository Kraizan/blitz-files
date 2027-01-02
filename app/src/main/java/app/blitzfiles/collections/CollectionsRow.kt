package app.blitzfiles.collections

import android.content.Context
import app.blitzfiles.R
import app.blitzfiles.design.ChipCard
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.accentIcon

/** Home's row of collections, scrolling sideways. Holding one gives what can be done with it. */
class CollectionsRow(
    private val context: Context,
    private val onOpen: (HomeCollection) -> Unit,
    private val onHold: (HomeCollection) -> Unit,
) {
    val view = SidewaysRow(context).apply {
        contentDescription = context.getString(R.string.collections)
    }

    private var all = emptyList<HomeCollection>()

    fun show(next: List<HomeCollection>) {
        if (next.size == all.size && next.indices.all {
                next[it].id == all[it].id && next[it].name == all[it].name &&
                    next[it].count == all[it].count
            }) return
        all = next
        view.row.removeAllViews()
        for (collection in next) {
            val detail = if (collection.saved) context.getString(R.string.saved_search)
                else context.resources.getQuantityString(
                    R.plurals.items, collection.count, collection.count)
            val id = if (collection.saved) R.drawable.ic_search else R.drawable.ic_collection
            val chip = ChipCard(context, collection.name, detail, context.getString(R.string.more),
                context.accentIcon(id))
            chip.contentDescription = if (collection.saved) {
                context.getString(R.string.saved_search_named, collection.name)
            } else {
                collection.name + ", " + context.resources.getQuantityString(
                    R.plurals.items, collection.count, collection.count)
            }
            chip.setOnClickListener { onOpen(collection) }
            chip.setOnLongClickListener {
                onHold(collection)
                true
            }
            view.addChip(chip)
        }
    }
}
