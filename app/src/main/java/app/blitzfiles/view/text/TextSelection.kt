package app.blitzfiles.view.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import java.text.BreakIterator

private const val SELECTION_ALPHA = 0x40
/** Where in a handle's picture its point is, as a share of its width. */
private const val HANDLE_POINT_LEFT = 0.75f
private const val HANDLE_POINT_RIGHT = 0.25f
private const val NONE = 0
private const val START = 1
private const val END = 2

/** A place between two characters. */
class TextPoint(val row: Long, val char: Int) {
    fun before(other: TextPoint) = row < other.row || (row == other.row && char < other.char)
}

/** What the selection needs from the view it is in. */
interface SelectionHost {
    /** The row and character at a point of the view. */
    fun pointAt(x: Float, y: Float): TextPoint?
    /** Where row [row]'s own top left is in the view, or null if it is not on screen. */
    fun origin(row: Long, out: FloatArray): Boolean
    fun prepared(row: Long): PreparedRow?
    fun copy(start: TextPoint, end: TextPoint)
}

/** Text picked by word, its two handles and the Copy bar. */
class TextSelection(private val view: View, private val host: SelectionHost) {
    private var start: TextPoint? = null
    private var end: TextPoint? = null
    private var held = NONE
    private var mode: ActionMode? = null
    private val paint = Paint().apply {
        color = view.context.getColor(R.color.ink)
        alpha = SELECTION_ALPHA
    }
    private val path = Path()
    private val origin = FloatArray(2)
    private val startHandle = handle(android.R.attr.textSelectHandleLeft)
    private val endHandle = handle(android.R.attr.textSelectHandleRight)
    private val reach = view.context.dp(Space.TOUCH) / 2f

    val active get() = start != null

    private fun handle(attribute: Int): Drawable? {
        val values = view.context.obtainStyledAttributes(intArrayOf(attribute))
        val drawable = values.getDrawable(0)
        values.recycle()
        return drawable
    }

    /** Picks the word under [x], [y]. False if there is no text there. */
    fun selectWord(x: Float, y: Float): Boolean {
        val point = host.pointAt(x, y) ?: return false
        val text = host.prepared(point.row)?.layout?.text?.toString() ?: return false
        if (text.isEmpty()) return false
        val words = BreakIterator.getWordInstance().apply { setText(text) }
        val at = point.char.coerceIn(0, text.length - 1)
        val to = words.following(at).let { if (it == BreakIterator.DONE) text.length else it }
        val from = words.previous().let { if (it == BreakIterator.DONE) 0 else it }
        start = TextPoint(point.row, from)
        end = TextPoint(point.row, to)
        showBar()
        view.invalidate()
        return true
    }

    fun clear() {
        if (!active) return
        start = null
        end = null
        held = NONE
        mode?.finish()
        view.invalidate()
    }

    /** True if the touch is on a handle, which then follows the finger. */
    fun grab(x: Float, y: Float): Boolean {
        held = when {
            near(start, x, y) -> START
            near(end, x, y) -> END
            else -> NONE
        }
        if (held != NONE) mode?.hide(Long.MAX_VALUE)
        return held != NONE
    }

    val dragging get() = held != NONE

    fun drag(x: Float, y: Float) {
        // The finger is below the line it moves.
        val point = host.pointAt(x, y - reach) ?: return
        var from = start ?: return
        var to = end ?: return
        if (held == START) from = point else to = point
        if (to.before(from)) {
            val swap = from
            from = to
            to = swap
            held = if (held == START) END else START
        }
        start = from
        end = to
        view.invalidate()
    }

    fun release() {
        held = NONE
        mode?.hide(0)
        moved()
    }

    fun moved() {
        mode?.invalidateContentRect()
    }

    private fun near(point: TextPoint?, x: Float, y: Float): Boolean {
        if (point == null || !spot(point)) return false
        return x >= origin[0] - reach && x <= origin[0] + reach && y >= origin[1] - reach / 2 &&
            y <= origin[1] + 2 * reach
    }

    /** Leaves where [point]'s line ends, in the view, in [origin]. */
    private fun spot(point: TextPoint): Boolean {
        val layout = host.prepared(point.row)?.layout ?: return false
        if (!host.origin(point.row, origin)) return false
        val at = point.char.coerceIn(0, layout.text.length)
        val line = layout.getLineForOffset(at)
        origin[0] += layout.getPrimaryHorizontal(at)
        origin[1] += layout.getLineBottom(line)
        return true
    }

    /** Behind the text of row [row], drawn with the canvas at the row's top left. */
    fun drawBehind(canvas: Canvas, row: PreparedRow) {
        val from = start ?: return
        val to = end ?: return
        val layout = row.layout ?: return
        if (row.index < from.row || row.index > to.row) return
        val length = layout.text.length
        val first = if (row.index == from.row) from.char.coerceIn(0, length) else 0
        val last = if (row.index == to.row) to.char.coerceIn(0, length) else length
        layout.getSelectionPath(first, last, path)
        canvas.drawPath(path, paint)
    }

    fun drawHandles(canvas: Canvas) {
        drawHandle(canvas, start ?: return, startHandle, HANDLE_POINT_LEFT)
        drawHandle(canvas, end ?: return, endHandle, HANDLE_POINT_RIGHT)
    }

    private fun drawHandle(canvas: Canvas, point: TextPoint, drawable: Drawable?, share: Float) {
        if (drawable == null || !spot(point)) return
        val left = (origin[0] - drawable.intrinsicWidth * share).toInt()
        val top = origin[1].toInt()
        drawable.setBounds(left, top, left + drawable.intrinsicWidth, top + drawable.intrinsicHeight)
        drawable.draw(canvas)
    }

    private fun showBar() {
        // One bar, moved: finishing it to make another would clear the new selection with it.
        mode?.let {
            it.invalidateContentRect()
            return
        }
        mode = view.startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, android.R.id.copy, Menu.NONE, R.string.text_copy)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val from = start
                val to = end
                if (from != null && to != null) host.copy(from, to)
                clear()
                return true
            }

            override fun onDestroyActionMode(destroyed: ActionMode) {
                mode = null
                clear()
            }

            override fun onGetContentRect(mode: ActionMode, v: View, outRect: Rect) {
                val from = start
                if (from != null && spot(from)) {
                    val x = origin[0].toInt()
                    val y = origin[1].toInt()
                    outRect.set(x, (y - reach).toInt().coerceAtLeast(0), x + 1, y)
                } else {
                    outRect.set(0, 0, v.width, v.height)
                }
            }
        }, ActionMode.TYPE_FLOATING)
    }
}
