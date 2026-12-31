package app.blitzfiles.browse

import app.blitzfiles.view.Box
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Perf
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressShape
import app.blitzfiles.design.slanted
import app.blitzfiles.ops.SelectionMark
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.ScrollStats
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.Thumbnails

/** The tick on a picked cell's corner, and its mark, dp. */
private const val BADGE = 24
private const val BADGE_TICK = 18

/**
 * One row, drawn whole. It has one size whatever it shows, so showing something else never asks
 * for a layout.
 */
@SuppressLint("ViewConstructor")
class FileRow(
    context: Context,
    private val metrics: RowMetrics,
    private val typeNames: Array<String>,
    val grid: Boolean,
) : TapView(context), PictureHolder {
    var text: RowText? = null
        private set

    /** The list and position of what [text] shows, which a newer list doesn't change. */
    var listing: Listing? = null
    var position = 0

    /** The row has been laid out at a width that [text] wasn't made for. */
    var onStale: (() -> Unit)? = null

    private var thumb: Thumbnails.Thumb? = null
    override val held get() = thumb
    /** The picture's path once the row has been drawn, and since when it has lacked it. */
    private var counted: String? = null
    private var missingSince = 0L

    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.selected)
    }
    private val matchPaint = Paint().apply { color = context.getColor(R.color.match) }
    private val matchInk = context.getColor(R.color.on_match)
    private val selectedInk = context.getColor(R.color.on_selected)
    private val tilePaint = Paint()
    /** The page's own colour, behind a picked cell's picture or tile. */
    private val groundPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint().apply { color = context.getColor(R.color.background) }
    }
    private val selectedShape = Path()
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)

    private var picked = false
    private var selecting = false
    /** What the mark was last set for, and when it started to slide in, or 0. */
    private var markedFor: RowText? = null
    private var markSince = 0L
    private val selectionMark by lazy(LazyThreadSafetyMode.NONE) {
        if (grid) SelectionMark(context, BADGE, BADGE_TICK) else SelectionMark(context)
    }

    init {
        // A picked row's press has its fill's shape; see drawSelected.
        val pad = if (grid) metrics.cellPad.toFloat() else 0f
        foreground = context.pressShape { w, h ->
            if (picked) {
                val edge = context.dp(Style.SELECTED_INSET).toFloat()
                if (grid) slanted(edge, edge, w - edge, h - edge, 0f, 0f)
                else slanted(0f, edge, w, h - edge, 0f, (h - edge * 2) * Style.TAN)
            } else {
                slanted(pad, pad, w - pad, h - pad, 0f, 0f)
            }
        }
    }

    /** Selection state, set after [show]. Long press does nothing while [picking]. */
    fun mark(next: Boolean, inSelection: Boolean, picking: Boolean) {
        val shown = text ?: return
        val before = markedFor
        markedFor = shown
        isLongClickable = !picking
        if (next == picked && inSelection == selecting) return
        val same = before != null && shown.samePath(before.listing, before.position)
        markSince = if (next && !picked && same) Perf.now() else 0L
        picked = next
        selecting = inSelection
        invalidate()
        if (accessibility.isEnabled) {
            parent?.notifySubtreeAccessibilityStateChanged(this, this, 0)
        }
    }

    private fun drawMark(canvas: Canvas, left: Float, top: Float) {
        val progress = SelectionMark.progress(markSince)
        selectionMark.draw(canvas, this, left, top, progress)
        if (progress < 1f) postInvalidateOnAnimation() else markSince = 0L
    }

    /** The thumbnail's side, in pixels. */
    private fun pictureSide(shown: RowText) =
        if (shown.grid) metrics.cellSide(shown.width) else metrics.cell

    /** Where the picture or mark is, in window pixels, or null before anything shows. */
    fun pictureBox(): Box? {
        val shown = text ?: return null
        val side = pictureSide(shown)
        val at = IntArray(2)
        getLocationInWindow(at)
        val left = if (grid) (width - side) / 2 else metrics.side
        val top = if (grid) metrics.cellPad else (height - side) / 2
        return Box((at[0] + left).toFloat(), (at[1] + top).toFloat(), side.toFloat(), side.toFloat())
    }

    fun show(next: RowText) {
        val old = text
        if (next === old) return
        text = next
        val side = pictureSide(next)
        if (next.thumbPath != old?.thumbPath || old != null && pictureSide(old) != side) {
            thumb = null
            takeThumbnail()
        } else if (thumb != null && next.modified >= 0 && next.modified != thumb?.modified) {
            thumb = null
        }
        if (old != null && next.looksLike(old)) return
        invalidate()
        if (accessibility.isEnabled) {
            parent?.notifySubtreeAccessibilityStateChanged(this, this, 0)
        }
    }

    fun dropThumbnail() {
        thumb = null
    }

    /** Takes this row's picture if it has arrived and the row lacks it. */
    fun takeThumbnail() {
        val shown = text ?: return
        val path = shown.thumbPath ?: return
        if (thumb?.soft == false) return
        // A remembered failure has no bitmap.
        val known = Thumbnails.cached(path, shown.modified, pictureSide(shown))
            ?.takeIf { it.bitmap != null } ?: return
        if (known === thumb) return
        thumb = known
        invalidate()
    }

    private fun count(shown: RowText) {
        val path = shown.thumbPath ?: return
        val now = thumb
        if (path !== counted) {
            counted = path
            missingSince = if (now == null) Perf.now() else 0L
            ScrollStats.firstDraw(now)
        } else if (missingSince != 0L && now != null) {
            ScrollStats.arrived(now, Perf.now() - missingSince)
            missingSince = 0L
        }
    }

    private fun drawPicture(canvas: Canvas, shown: Thumbnails.Thumb, left: Float, top: Float,
        paint: Paint?) {
        val picture = shown.bitmap ?: return
        canvas.drawBitmap(picture, left, top, paint)
        if (shown.video) PlayMark.draw(canvas, left, top, picture.width, picture.height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, if (grid) metrics.cellHeight(width) else metrics.height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val made = text?.width ?: return
        // Columns differ by a pixel where the width doesn't divide.
        if (if (grid) kotlin.math.abs(w - made) > 1 else w != made) onStale?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        val shown = text ?: return
        val start = Perf.now()
        count(shown)
        if (shown.grid) {
            drawCell(canvas, shown)
            Perf.frame.drawNs += Perf.now() - start
            return
        }

        if (picked) drawSelected(canvas)
        val cellTop = ((height - metrics.cell) / 2).toFloat()
        val left = metrics.side.toFloat()
        // The icon or picture gives way to the mark as it slides in.
        val progress = if (picked) SelectionMark.progress(markSince) else 0f
        if (progress < 1f) {
            tilePaint.alpha = (255 * (1 - progress)).toInt()
            val picture = thumb
            if (picture != null) {
                drawPicture(canvas, picture, left, cellTop, tilePaint)
            } else if (!picked) {
                canvas.drawBitmap(shown.tile, left, cellTop, tilePaint)
            }
        }
        if (picked) drawMark(canvas, left, cellTop)

        val name = shown.nameLayout
        // Right-to-left names are laid out against the right edge; line them up with the rest.
        drawName(canvas, shown, metrics.textLeft - name.getLineLeft(0), metrics.nameBaseline)

        val detail = shown.detailLayout
        if (detail != null) {
            canvas.save()
            canvas.translate(metrics.textLeft - detail.getLineLeft(0),
                metrics.detailBaseline - detail.getLineBaseline(0))
            drawMarked(canvas, detail, shown.detailMark)
            canvas.restore()
        }
        Perf.frame.drawNs += Perf.now() - start
    }

    /** Spark across the row, its far end cut at the lightning's angle. */
    private fun drawSelected(canvas: Canvas) {
        val edge = context.dp(Style.SELECTED_INSET).toFloat()
        selectedShape.slanted(0f, edge, width.toFloat(), height - edge, 0f,
            (height - edge * 2) * Style.TAN)
        canvas.drawPath(selectedShape, selectedPaint)
    }

    /** Text over spark is in its own ink. Only the colour changes, which layout doesn't use. */
    private inline fun inked(paint: android.text.TextPaint, draw: () -> Unit) {
        if (!picked) return draw()
        val color = paint.color
        paint.color = selectedInk
        draw()
        paint.color = color
    }

    private fun drawCell(canvas: Canvas, shown: RowText) {
        val side = metrics.cellSide(shown.width)
        val left = (width - side) / 2
        val top = metrics.cellPad
        // A straight tile behind the whole cell, so that no slant crosses the name. It shows
        // round the picture as a frame; the picture keeps its size and place.
        if (picked) {
            val edge = context.dp(Style.SELECTED_INSET).toFloat()
            canvas.drawRect(edge, edge, width - edge, height - edge, selectedPaint)
            canvas.drawRect(left.toFloat(), top.toFloat(), (left + side).toFloat(),
                (top + side).toFloat(), groundPaint)
        }
        val picture = thumb
        if (picture != null) {
            drawPicture(canvas, picture, left.toFloat(), top.toFloat(), null)
        } else {
            canvas.drawBitmap(shown.tile, left + (side - shown.tile.width) / 2f,
                top + (side - shown.tile.height) / 2f, null)
        }
        // The layout centres its lines in the cell's side.
        drawName(canvas, shown, left.toFloat(), metrics.cellBaseline(shown.width))
        if (picked) drawMark(canvas, left.toFloat(), top.toFloat())
    }

    private fun drawName(canvas: Canvas, shown: RowText, x: Float, y: Float) {
        val name = shown.nameLayout
        canvas.save()
        canvas.translate(x, y - name.getLineBaseline(0))
        drawMarked(canvas, name, shown.mark)
        canvas.restore()
    }

    /** [text] with the letters under [mark] highlighted. */
    private fun drawMarked(canvas: Canvas, text: Layout, mark: Path?) {
        if (mark == null) {
            inked(text.paint) { text.draw(canvas) }
            return
        }
        canvas.drawPath(mark, matchPaint)
        canvas.save()
        canvas.clipOutPath(mark)
        inked(text.paint) { text.draw(canvas) }
        canvas.restore()
        // The matched letters again, in the highlight's ink and struck twice to be bold.
        // Only the colour changes, which text being laid out elsewhere doesn't depend on.
        canvas.save()
        canvas.clipPath(mark)
        val paint = text.paint
        val ink = paint.color
        paint.color = matchInk
        text.draw(canvas)
        canvas.translate(metrics.bold, 0f)
        text.draw(canvas)
        paint.color = ink
        canvas.restore()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val shown = text ?: return
        info.text = shown.name
        // A description is read in place of the text, so it has to say the name too.
        info.contentDescription = listOfNotNull(shown.name, shown.title, typeNames[shown.icon])
            .joinToString(", ")
        // "Similar names" is only drawn over the row, so the row says it, as a heading.
        val heading = when (position) {
            listing?.inside?.from -> R.string.inside_pdfs
            listing?.similarFrom -> R.string.similar_names
            else -> 0
        }
        if (heading != 0) {
            info.contentDescription = context.getString(heading) + ", " + info.contentDescription
        }
        info.isHeading = heading != 0
        info.stateDescription = if (shown.title == null) shown.detail else shown.said
        val click = when {
            !selecting -> R.string.open
            picked -> R.string.deselect
            else -> R.string.select
        }
        if (selecting) {
            info.isSelected = picked
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = picked
        }
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(click)))
        if (isLongClickable && !selecting) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.select)))
        }
    }
}
