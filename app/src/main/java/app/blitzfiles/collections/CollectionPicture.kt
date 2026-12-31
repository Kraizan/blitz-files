package app.blitzfiles.collections

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.browse.hasPreview
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.textOf
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.drawKind
import app.blitzfiles.design.icon
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails

/** Between the previews, dp. */
private const val GAP = 2

/**
 * A collection's picture, [side] pixels square: up to four of its newest files sharing it, or the
 * mark of a saved search or of a collection with nothing in it.
 */
@SuppressLint("ViewConstructor")
class CollectionPicture(context: Context, info: CollectionInfo, private val side: Int) :
    View(context) {
    private class Cell(val box: RectF, val kind: Int) {
        var thumb: Thumbnails.Thumb? = null
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val saved = info.search != null
    private val cells: List<Cell>

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val newest = if (saved) emptyList() else info.newest
        val gap = context.dp(GAP)
        val half = (side - gap) / 2f
        val full = side.toFloat()
        val count = newest.size
        cells = newest.mapIndexed { i, (file, folder) ->
            // One takes it all, two share it side by side, a third halves the second's side.
            val left = if (i == 0 || count == 4 && i == 2) 0f else full - half
            val top = when {
                count == 3 && i == 2 || count == 4 && i >= 2 -> full - half
                else -> 0f
            }
            val wide = if (count == 1) full else half
            val tall = if (count <= 2 || count == 3 && i == 0) full else half
            val name = String(nameIn(file), Charsets.UTF_8)
            Cell(RectF(left, top, left + wide, top + tall),
                if (folder) ICON_FOLDER else iconFor(name)).also { cell ->
                val text = textOf(file)
                if (folder || text == null || !hasPreview(name)) return@also
                Thumbnails.load(text, cell.kind == ICON_VIDEO, wide.toInt(), tall.toInt()) {
                    cell.thumb = it
                    invalidate()
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(side, side)

    override fun onDraw(canvas: Canvas) {
        if (cells.isEmpty()) {
            paint.color = context.getColor(R.color.tile)
            canvas.drawRect(0f, 0f, side.toFloat(), side.toFloat(), paint)
            val icon = context.dp(Style.ICON)
            val at = (side - icon) / 2
            context.icon(if (saved) R.drawable.ic_search else R.drawable.ic_collection,
                R.color.ink_soft).apply { setBounds(at, at, at + icon, at + icon) }.draw(canvas)
            return
        }
        for (cell in cells) {
            val box = cell.box
            val image = cell.thumb?.bitmap
            if (image != null) {
                // The middle of the picture, in the cell's own shape.
                val scale = maxOf(box.width() / image.width, box.height() / image.height)
                canvas.save()
                canvas.clipRect(box)
                canvas.translate(box.centerX() - image.width * scale / 2,
                    box.centerY() - image.height * scale / 2)
                canvas.scale(scale, scale)
                canvas.drawBitmap(image, 0f, 0f, null)
                canvas.restore()
                if (cell.thumb?.video == true) PlayMark.draw(canvas, box.left, box.top,
                    box.width().toInt(), box.height().toInt())
                continue
            }
            val tone = Tone.of(cell.kind)
            paint.color = context.getColor(tone.fill)
            canvas.drawRect(box, paint)
            paint.color = context.getColor(tone.on)
            val mark = (minOf(box.width(), box.height()) * 0.7f).toInt()
            drawKind(context, canvas, cell.kind, tone.on, paint, path,
                (box.centerX() - mark / 2).toInt(), (box.centerY() - mark / 2).toInt(), mark)
        }
    }
}
