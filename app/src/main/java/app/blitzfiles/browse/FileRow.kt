package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Perf
import app.blitzfiles.design.Radius
import app.blitzfiles.design.SelectionMark
import app.blitzfiles.design.TapView
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressRounded
import app.blitzfiles.design.pressTint
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.ScrollStats
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.view.Box

/** The tick on a picked cell's corner, and its mark, dp. */
private const val BADGE = 24
private const val BADGE_TICK = 18

/**
 * One row, drawn whole. It has one size whatever it shows, so showing something else never asks
 * for a layout.
 *
 * A finger slides down the marks to pick a range. In a folder's list, marks of rows picked next to
 * each other are joined by a thread; nothing leads to a row that isn't picked, or off the list.
 */
@SuppressLint("ViewConstructor")
class FileRow(
    context: Context,
    private val metrics: RowMetrics,
    private val typeNames: Array<String>,
    private val art: TypeArt,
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
    private val matchPaint = Paint().apply { color = context.getColor(R.color.accent) }
    private val linePaint = Paint().apply { color = context.getColor(R.color.line) }
    private val tilePaint = Paint()
    /** A picked row's mark, made when it is picked. */
    private var pickedTile: Bitmap? = null
    /** Where a thumbnail's corners are clipped to, at the origin, and for which side. */
    private val corners = Path()
    private var cornersFor = 0
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)

    private var picked = false
    private var selecting = false
    /** Whether the rows above and below are picked too, and this one is. */
    private var above = false
    private var below = false
    /** What the mark was last set for, and when it started to slide in, or 0. */
    private var markedFor: RowText? = null
    private var markSince = 0L
    private val selectionMark by lazy(LazyThreadSafetyMode.NONE) {
        if (grid) SelectionMark(context, BADGE, BADGE_TICK) else SelectionMark(context)
    }

    init {
        foreground = if (grid) context.pressRounded(Radius.TILE, metrics.cellPad, metrics.cellPad)
            else context.pressTint()
    }

    /** Whether a finger at [x] is on the mark, and may slide from it to pick a range. */
    fun onMark(x: Float) = !grid &&
        if (layoutDirection == LAYOUT_DIRECTION_RTL) x > width - metrics.textLeft
        else x < metrics.textLeft

    /**
     * Selection state, set after [show]; [joinAbove] and [joinBelow] say that the neighbour is
     * picked. Long press does nothing while [picking].
     */
    fun mark(
        next: Boolean, inSelection: Boolean, picking: Boolean,
        joinAbove: Boolean, joinBelow: Boolean,
    ) {
        val shown = text ?: return
        val before = markedFor
        markedFor = shown
        isLongClickable = !picking
        val up = next && joinAbove
        val down = next && joinBelow
        if (up != above || down != below) {
            above = up
            below = down
            invalidate()
        }
        if (next == picked && inSelection == selecting) return
        val same = before != null && shown.samePath(before.listing, before.position)
        markSince = if (next && !picked && same) Perf.now() else 0L
        picked = next
        selecting = inSelection
        if (next) pickedTile = art.of(shown.icon, shown.name, grid, picked = true)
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
        if (picked) pickedTile = art.of(next.icon, next.name, grid, picked = true)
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
        val side = picture.width
        if (side != cornersFor) {
            cornersFor = side
            val round = context.dp(if (grid) Radius.TILE else Radius.MARK).toFloat()
            corners.rewind()
            corners.addRoundRect(0f, 0f, side.toFloat(), picture.height.toFloat(), round, round,
                Path.Direction.CW)
        }
        canvas.save()
        canvas.translate(left, top)
        canvas.clipPath(corners)
        canvas.drawBitmap(picture, 0f, 0f, paint)
        if (shown.video) PlayMark.draw(canvas, 0f, 0f, side, picture.height)
        canvas.restore()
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

        val w = width.toFloat()
        val h = height.toFloat()
        val cellTop = ((height - metrics.cell) / 2).toFloat()
        val left = metrics.side.toFloat()
        if (picked) canvas.drawRect(0f, 0f, w, h, selectedPaint)
        if ((above || below) && listing?.dir != null && listing?.isResults == false) {
            val x = left + (metrics.cell - metrics.wire) / 2f
            if (above) canvas.drawRect(x, 0f, x + metrics.wire, cellTop, matchPaint)
            if (below) {
                canvas.drawRect(x, cellTop + metrics.cell, x + metrics.wire, h, matchPaint)
            }
        }
        if (position > 0 && !picked) {
            canvas.drawRect(metrics.textLeft.toFloat(), 0f, w, metrics.line.toFloat(), linePaint)
        }
        val progress = if (picked) SelectionMark.progress(markSince) else 0f
        val picture = thumb
        if (picture != null) {
            // The picture gives way to the tick as it slides in.
            if (progress < 1f) {
                tilePaint.alpha = (255 * (1 - progress)).toInt()
                drawPicture(canvas, picture, left, cellTop, tilePaint)
            }
            if (picked) drawMark(canvas, left, cellTop)
        } else {
            if (progress < 1f) canvas.drawBitmap(shown.tile, left, cellTop, null)
            if (picked) drawPickedTile(canvas, left, cellTop, progress)
        }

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

    /** The mark's tile fills with the accent, keeping its letters. */
    private fun drawPickedTile(canvas: Canvas, left: Float, top: Float, progress: Float) {
        val tile = pickedTile ?: return
        tilePaint.alpha = (255 * progress).toInt()
        canvas.drawBitmap(tile, left, top, tilePaint)
        if (progress < 1f) postInvalidateOnAnimation() else markSince = 0L
    }

    private fun drawCell(canvas: Canvas, shown: RowText) {
        val side = metrics.cellSide(shown.width)
        val left = (width - side) / 2
        val top = metrics.cellPad
        if (picked) {
            val edge = metrics.cellPad / 2f
            val round = context.dp(Radius.CARD).toFloat()
            canvas.drawRoundRect(edge, edge, width - edge, height - edge, round, round,
                selectedPaint)
        }
        val picture = thumb
        if (picture != null) {
            drawPicture(canvas, picture, left.toFloat(), top.toFloat(), null)
        } else {
            val tile = (if (picked) pickedTile else null) ?: shown.tile
            canvas.drawBitmap(tile, left + (side - tile.width) / 2f,
                top + (side - tile.height) / 2f, null)
        }
        // The layout centres its lines in the cell's side.
        drawName(canvas, shown, left.toFloat(), metrics.cellBaseline(shown.width))
        if (picked && picture != null) drawMark(canvas, left.toFloat(), top.toFloat())
    }

    private fun drawName(canvas: Canvas, shown: RowText, x: Float, y: Float) {
        val name = shown.nameLayout
        canvas.save()
        canvas.translate(x, y - name.getLineBaseline(0))
        drawMarked(canvas, name, shown.mark)
        canvas.restore()
    }

    /** [text] with the letters under [mark] bold and underlined. */
    private fun drawMarked(canvas: Canvas, text: Layout, mark: Path?) {
        if (mark == null) return text.draw(canvas)
        canvas.save()
        canvas.clipOutPath(mark)
        text.draw(canvas)
        canvas.restore()
        // The matched letters struck twice to be bold.
        canvas.save()
        canvas.clipPath(mark)
        text.draw(canvas)
        canvas.translate(metrics.bold, 0f)
        text.draw(canvas)
        canvas.translate(-metrics.bold, 0f)
        for (i in 0 until text.lineCount) {
            val under = text.getLineBaseline(i) + metrics.wire.toFloat()
            canvas.drawRect(0f, under, text.width.toFloat(), under + metrics.wire, matchPaint)
        }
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
