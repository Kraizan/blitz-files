package app.blitzfiles.design

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.markText

/** The folder in a list, dp wide, and how far its corners are rounded, in its own units. */
private const val LIST_FOLDER = 34
private const val FOLDER_ROUND = 3f
/** A grid's file tile, and where its letters start, dp. */
private const val TILE_WIDE = 56
private const val TILE_HIGH = 60
private const val TILE_PAD = 7

/**
 * A kind's colours: [fill] and [on] it, always used as a pair, and [mark], its colour on the
 * ground. Folders are solid ink.
 */
class Tone(
    @param:ColorRes @get:ColorRes val fill: Int,
    @param:ColorRes @get:ColorRes val on: Int,
    @param:ColorRes @get:ColorRes val mark: Int,
) {
    companion object {
        private val other = Tone(R.color.fill_other, R.color.on_other, R.color.mark_other)

        /** Indexed by the ICON_ constants. */
        private val all = arrayOf(
            Tone(R.color.strong, R.color.on_strong, R.color.strong),
            other,
            Tone(R.color.fill_audio, R.color.on_audio, R.color.mark_audio),
            Tone(R.color.fill_image, R.color.on_image, R.color.mark_image),
            Tone(R.color.fill_video, R.color.on_video, R.color.mark_video),
            Tone(R.color.fill_doc, R.color.on_doc, R.color.mark_doc),
            Tone(R.color.fill_apps, R.color.on_apps, R.color.mark_apps),
            Tone(R.color.fill_zip, R.color.on_zip, R.color.mark_zip),
            Tone(R.color.fill_pdf, R.color.on_pdf, R.color.mark_pdf),
            Tone(R.color.fill_sheet, R.color.on_sheet, R.color.mark_sheet),
        )

        fun of(kind: Int) = all[kind]
    }
}

private const val KEPT = 160

/**
 * What stands for a file without a picture: a folder shape, or the extension in the kind's colour;
 * in the grid, a cut tile. Each is made once for an extension, and belongs to one theme (the
 * activity's). Rows draw it as one bitmap. Any thread.
 */
class TypeArt(private val context: Context) {
    private val made = HashMap<String, Bitmap>()

    private fun sp(value: Float) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)

    /** For the file [name] of [kind], as a row or a grid cell. */
    fun of(kind: Int, name: String, grid: Boolean): Bitmap {
        val text = if (kind == ICON_FOLDER) null else markText(name)
        return get("$kind $grid $text") {
            if (kind == ICON_FOLDER) folder(context.dp(if (grid) 56 else 44), grid)
            else if (grid) tile(kind, text) else letters(kind, text)
        }
    }

    @Synchronized
    private fun get(key: String, make: () -> Bitmap): Bitmap = made[key] ?: make().also {
        // A folder of thousands of odd extensions mustn't keep a picture for each.
        if (made.size >= KEPT) made.clear()
        it.prepareToDraw()
        made[key] = it
    }

    private fun bitmap(wide: Int, tall: Int) =
        Bitmap.createBitmap(wide, tall, Bitmap.Config.ARGB_8888)

    private fun paint(@ColorRes color: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) }

    private fun folder(side: Int, grid: Boolean) = bitmap(side, side).also {
        val canvas = Canvas(it)
        val wide = if (grid) side.toFloat() else context.dp(LIST_FOLDER).toFloat()
        val unit = wide / Style.FOLDER_WIDE
        canvas.translate((side - wide) / 2, (side - Style.FOLDER_HIGH * unit) / 2)
        canvas.scale(unit, unit)
        canvas.drawPath(folderPath(), paint(R.color.strong))
    }

    /** The folder in its own units, its corners rounded. */
    private fun folderPath() = Path().apply {
        val round = FOLDER_ROUND
        val wide = Style.FOLDER_WIDE
        val high = Style.FOLDER_HIGH
        val tab = Style.FOLDER_TAB_HIGH
        moveTo(0f, round)
        quadTo(0f, 0f, round, 0f)
        lineTo(Style.FOLDER_TAB, 0f)
        lineTo(Style.FOLDER_TAB_END, tab)
        lineTo(wide - round, tab)
        quadTo(wide, tab, wide, tab + round)
        lineTo(wide, high - round)
        quadTo(wide, high, wide - round, high)
        lineTo(round, high)
        quadTo(0f, high, 0f, high - round)
        close()
    }

    /** The extension alone, shrunk to fit the slot; a plain file mark without one. */
    private fun letters(kind: Int, text: String?) = bitmap(context.dp(Space.PICTURE), context.dp(Space.PICTURE)).also {
        val canvas = Canvas(it)
        val side = it.width
        if (text == null) {
            plain(canvas, side / 2, side / 2, Tone.of(kind).mark)
            return@also
        }
        val paint = paint(Tone.of(kind).mark).apply {
            typeface = Style.CONDENSED
            textSize = sp(Style.MARK)
            textAlign = Paint.Align.CENTER
        }
        val wide = paint.measureText(text)
        if (wide > side) paint.textSize *= side / wide
        canvas.drawText(text, side / 2f, side / 2f - (paint.ascent() + paint.descent()) / 2, paint)
    }

    private fun plain(canvas: Canvas, x: Int, y: Int, @ColorRes color: Int) {
        val half = context.dp(Style.ICON / 2)
        context.icon(R.drawable.ic_document, color).apply {
            setBounds(x - half, y - half, x + half, y + half)
        }.draw(canvas)
    }

    private fun tile(kind: Int, text: String?) = bitmap(context.dp(TILE_WIDE), context.dp(TILE_HIGH)).also {
        val canvas = Canvas(it)
        val wide = it.width.toFloat()
        val tall = it.height.toFloat()
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(wide - tall * Style.TAN, 0f)
            lineTo(wide, tall)
            lineTo(0f, tall)
            close()
        }
        canvas.drawPath(path, paint(Tone.of(kind).fill))
        if (text == null) {
            plain(canvas, it.width / 2, it.height / 2, Tone.of(kind).on)
            return@also
        }
        val paint = paint(Tone.of(kind).on).apply {
            typeface = Style.CONDENSED
            textSize = sp(Style.MARK)
        }
        val pad = context.dp(TILE_PAD)
        val room = wide - pad * 2
        val needed = paint.measureText(text)
        if (needed > room) paint.textSize *= room / needed
        canvas.drawText(text, pad.toFloat(), tall - pad, paint)
    }
}
