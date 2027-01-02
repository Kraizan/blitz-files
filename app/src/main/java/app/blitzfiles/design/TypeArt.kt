package app.blitzfiles.design

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.markText

/** A grid's tile, dp. A row's is [Space.PICTURE]. */
private const val GRID_TILE = 60
private const val GRID_FOLDER = 34
/** Room kept beside the letters of an extension, dp. */
private const val MARK_MARGIN = 4
private const val KEPT = 200

/** The icon of a file or folder of [kind] that has no letters or picture. */
@DrawableRes
fun kindIcon(kind: Int) = when (kind) {
    ICON_FOLDER -> R.drawable.ic_folder
    ICON_IMAGE -> R.drawable.ic_image
    ICON_VIDEO -> R.drawable.ic_video
    ICON_AUDIO -> R.drawable.ic_audio
    else -> R.drawable.ic_document
}

/**
 * What stands for a file without a picture: a rounded tile with a folder in the accent, or the
 * extension in soft ink. A [picked] one is filled with the accent. Each is made once for an
 * extension, and belongs to one theme (the activity's). Rows draw it as one bitmap. Any thread.
 */
class TypeArt(private val context: Context) {
    private val made = HashMap<String, Bitmap>()

    /** For the file [name] of [kind], as a row or a grid cell. */
    fun of(kind: Int, name: String, grid: Boolean, picked: Boolean = false): Bitmap {
        val text = if (kind == ICON_FOLDER) null else markText(name)
        return get("$kind $grid $picked $text") { tile(kind, text, grid, picked) }
    }

    @Synchronized
    private fun get(key: String, make: () -> Bitmap): Bitmap = made[key] ?: make().also {
        // A folder of thousands of odd extensions mustn't keep a picture for each.
        if (made.size >= KEPT) made.clear()
        it.prepareToDraw()
        made[key] = it
    }

    private fun tile(kind: Int, text: String?, grid: Boolean, picked: Boolean): Bitmap {
        val side = context.dp(if (grid) GRID_TILE else Space.PICTURE)
        val tile = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        context.rounded(if (picked) R.color.accent else R.color.surface_high,
            if (grid) Radius.TILE else Radius.MARK).apply { setBounds(0, 0, side, side) }.draw(canvas)
        @ColorRes val ink = when {
            picked -> R.color.on_accent
            kind == ICON_FOLDER -> R.color.accent
            else -> R.color.ink_soft
        }
        if (text == null) {
            val icon = context.dp(if (grid && kind == ICON_FOLDER) GRID_FOLDER else Style.ICON)
            val at = (side - icon) / 2
            context.icon(kindIcon(kind), ink).apply { setBounds(at, at, at + icon, at + icon) }
                .draw(canvas)
            return tile
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(ink)
            typeface = Style.BOLD
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                if (grid) Style.SECONDARY else Style.TINY, context.resources.displayMetrics)
            textAlign = Paint.Align.CENTER
        }
        val room = side - context.dp(MARK_MARGIN) * 2f
        val wide = paint.measureText(text)
        if (wide > room) paint.textSize *= room / wide
        canvas.drawText(text, side / 2f, side / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        return tile
    }
}
