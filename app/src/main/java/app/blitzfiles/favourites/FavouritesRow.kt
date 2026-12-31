package app.blitzfiles.favourites

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.CutChip
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.TapView
import app.blitzfiles.design.Tone
import app.blitzfiles.design.drawKind

/** The longest a name is before its middle is left out, dp. */
private const val LONGEST_NAME = 180

/** A favourite: what kind it is and its name. */
private fun chip(context: Context, favourite: Favourite): TapView {
    val name = String(nameIn(favourite.path), Charsets.UTF_8)
    val kind = if (favourite.folder) ICON_FOLDER else iconFor(name)
    val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(Tone.of(kind).mark)
    }
    val folder = Path()
    return CutChip(context, name, "", LONGEST_NAME,
        context.getString(R.string.remove_from_favourites)) { canvas, left, top, side ->
        drawKind(context, canvas, kind, Tone.of(kind).mark, mark, folder, left, top, side)
    }.also { it.contentDescription = name + ", " +
        context.resources.getStringArray(R.array.type_names)[kind] }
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
            if (favourite.folder) {
                chip.onDown = { onPress(favourite) }
                chip.onAbort = onPressAbort
            }
            view.addChip(chip)
        }
        return true
    }
}
