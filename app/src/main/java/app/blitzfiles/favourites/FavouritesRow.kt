package app.blitzfiles.favourites

import android.content.Context
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.ChipCard
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.accentIcon
import app.blitzfiles.design.kindIcon
import app.blitzfiles.design.onFingerDown

/** A favourite: what kind it is and its name. */
private fun chip(context: Context, favourite: Favourite): ChipCard {
    val name = String(nameIn(favourite.path), Charsets.UTF_8)
    val kind = if (favourite.folder) ICON_FOLDER else iconFor(name)
    return ChipCard(context, name, "", context.getString(R.string.remove_from_favourites),
        context.accentIcon(kindIcon(kind))).also {
        it.contentDescription = name + ", " +
            context.resources.getStringArray(R.array.type_names)[kind]
    }
}

/** Home's row of favourites, scrolling sideways. Holding one asks to remove it. */
class FavouritesRow(
    private val context: Context,
    private val onOpen: (Favourite) -> Unit,
    private val onHold: (Favourite) -> Unit,
    private val onPress: (Favourite) -> Unit,
    private val onPressAbort: () -> Unit,
) {
    val view = SidewaysRow(context).apply {
        contentDescription = context.getString(R.string.favourites)
        visibility = View.GONE
    }

    private var all = emptyList<Favourite>()

    val empty get() = all.isEmpty()

    /** Whether anything changed. */
    fun show(next: List<Favourite>): Boolean {
        if (next.size == all.size && next.indices.all {
                next[it].folder == all[it].folder && next[it].path.contentEquals(all[it].path)
            }) return false
        all = next
        view.row.removeAllViews()
        for (favourite in next) {
            val chip = chip(context, favourite)
            chip.setOnClickListener { onOpen(favourite) }
            chip.setOnLongClickListener {
                onHold(favourite)
                true
            }
            // A folder's listing starts as the finger goes down.
            if (favourite.folder) chip.onFingerDown(onPressAbort) { onPress(favourite) }
            view.addChip(chip)
        }
        return true
    }
}
