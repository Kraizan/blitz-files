package app.blitzfiles.collections

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.browse.hasPreview
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.textOf
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.kindIcon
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

    private val corners = Path()
    private val marks = HashMap<Int, Drawable>()
    private val ground = context.getColor(R.color.surface_high)
    private val saved = info.search != null
    private val cells: List<Cell>
    private val whole = RectF(0f, 0f, side.toFloat(), side.toFloat())

    init {
        mark(if (saved) R.drawable.ic_search else R.drawable.ic_collection)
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val round = context.dp(Radius.MARK).toFloat()
        corners.rewind()
        corners.addRoundRect(0f, 0f, side.toFloat(), side.toFloat(), round, round,
            Path.Direction.CW)
    }

    /** The icon for [kind], made before it is first drawn. */
    private fun mark(id: Int) = marks.getOrPut(id) { context.icon(id, R.color.ink_soft) }

    private fun Canvas.mark(id: Int, box: RectF, size: Int) {
        val icon = mark(id)
        val left = (box.centerX() - size / 2).toInt()
        val top = (box.centerY() - size / 2).toInt()
        icon.setBounds(left, top, left + size, top + size)
        icon.draw(this)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.clipPath(corners)
        canvas.drawColor(ground)
        if (cells.isEmpty()) {
            canvas.mark(if (saved) R.drawable.ic_search else R.drawable.ic_collection, whole,
                context.dp(Style.ICON))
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
            canvas.mark(kindIcon(cell.kind), box,
                minOf(context.dp(Style.ICON), (minOf(box.width(), box.height()) * 0.7f).toInt()))
        }
    }
}
