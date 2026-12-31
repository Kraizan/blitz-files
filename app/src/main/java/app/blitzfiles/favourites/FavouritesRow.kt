package app.blitzfiles.favourites

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import app.blitzfiles.R
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.CutChip
import app.blitzfiles.design.Space
import app.blitzfiles.design.TapView
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.drawFolder
import app.blitzfiles.design.icon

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
        if (favourite.folder) {
            drawFolder(canvas, folder, mark, left.toFloat(), top + side * 0.1f,
                side.toFloat(), side * 0.8f)
        } else {
            val id = when (kind) {
                ICON_IMAGE -> R.drawable.ic_image
                ICON_VIDEO -> R.drawable.ic_video
                ICON_AUDIO -> R.drawable.ic_audio
                else -> R.drawable.ic_document
            }
            context.icon(id, Tone.of(kind).mark).apply {
                setBounds(left, top, left + side, top + side)
            }.draw(canvas)
        }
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
    private val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    }

    val view = HorizontalScrollView(context).apply {
        contentDescription = context.getString(R.string.favourites)
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        addView(row)
    }

    private var all = emptyList<Favourite>()

    val empty get() = all.isEmpty()

    /** Whether anything changed. */
    fun show(next: List<Favourite>): Boolean {
        if (next.size == all.size && next.indices.all {
                next[it].folder == all[it].folder && next[it].path.contentEquals(all[it].path)
            }) return false
        all = next
        row.removeAllViews()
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
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = context.dp(Space.SMALL) })
        }
        return true
    }
}
