package app.blitzfiles.ops

import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.design.dp
import kotlin.math.abs

/** A range being dragged scrolls the list this near its ends, by this much a frame, dp. */
private const val SCROLL_EDGE = 56
private const val SCROLL_STEP = 8

/**
 * Picks a range by dragging: after a long press, which calls [begin], or by sliding down from a
 * row's mark, which [onMark] finds. A tap on a mark picks or drops its row. Anywhere else the
 * list scrolls. [RangeGesture] decides what the finger's movement means.
 */
class DragSelect(
    private val list: RecyclerView,
    /** Stretches the range to the entry at a position of the list shown. */
    private val reach: (gesture: RangeGesture, position: Int) -> Unit,
    /** The finger that long-pressed has lifted, or the gesture was taken away. */
    private val released: () -> Unit,
    /** The position of the row whose mark is at a point of the list, or -1. */
    private val onMark: (x: Float, y: Float) -> Int,
    /** A slide has started from that row's mark, which calls [begin]. */
    private val slid: (position: Int, rawX: Float, rawY: Float) -> Unit,
    private val markTapped: (position: Int) -> Unit,
) : RecyclerView.OnItemTouchListener {
    /** The row whose mark the finger went down on, until it is known what the finger does. */
    private var mark = RecyclerView.NO_POSITION
    private var downX = 0f
    private var downY = 0f
    private val gesture = RangeGesture(ViewConfiguration.get(list.context).scaledTouchSlop.toFloat())
    /** The long press's finger is still down, whether or not a range can still follow it. */
    private var pressing = false
    /** Where the finger is on the screen: the list may move under it. */
    private var x = 0f
    private var y = 0f
    /** Where the long press was: the list only scrolls for a finger dragged on from there. */
    private var startY = 0f
    private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
    private var scrolling = false
    private val location = IntArray(2)
    private val edge = list.context.dp(SCROLL_EDGE)
    private val step = list.context.dp(SCROLL_STEP)

    /** The finger's place in the list as it is laid out now. */
    private fun inList(): Pair<Float, Float> {
        list.getLocationOnScreen(location)
        return x - location[0] to y - location[1]
    }

    private val autoScroll = object : Runnable {
        override fun run() {
            val at = inList().second
            val by = if (at < edge && y < startY - slop) -step
                else if (at > list.height - edge && y > startY + slop) step else 0
            scrolling = gesture.active && by != 0 && list.canScrollVertically(by)
            if (!scrolling) return
            list.scrollBy(0, by)
            follow()
            list.postOnAnimation(this)
        }
    }

    /** The long press on [key], at [position], fired with the finger at [rawX], [rawY]. */
    fun begin(key: String, position: Int, rawX: Float, rawY: Float) {
        gesture.begin(key, position, rawX, rawY)
        pressing = true
        x = rawX
        y = rawY
        startY = rawY
        list.parent?.requestDisallowInterceptTouchEvent(true)
    }

    /** Ends the range; the finger may still be down. */
    fun stop() {
        gesture.end()
        scrolling = false
        list.removeCallbacks(autoScroll)
    }

    fun release() {
        stop()
        if (!pressing) return
        pressing = false
        released()
    }

    private fun follow() {
        val (inX, inY) = inList()
        val child = list.findChildViewUnder(inX.coerceIn(1f, list.width - 1f),
            inY.coerceIn(1f, list.height - 1f)) ?: return
        val to = list.getChildAdapterPosition(child)
        if (to != RecyclerView.NO_POSITION) reach(gesture, to)
    }

    private fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                x = event.rawX
                y = event.rawY
                if (gesture.move(x, y)) {
                    follow()
                    if (!scrolling) autoScroll.run()
                }
            }
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
        }
    }

    /** What a finger that went down on a mark does next. True once it is ours. */
    private fun fromMark(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A touch that stops a fling is only that.
                mark = if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE) onMark(e.x, e.y)
                    else RecyclerView.NO_POSITION
                downX = e.rawX
                downY = e.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (mark == RecyclerView.NO_POSITION) return false
                val across = abs(e.rawX - downX)
                val down = abs(e.rawY - downY)
                if (maxOf(across, down) <= slop) return false
                val from = mark
                mark = RecyclerView.NO_POSITION
                if (down < across) return false
                slid(from, downX, downY)
                if (!pressing) return false
                touch(e)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val from = mark
                mark = RecyclerView.NO_POSITION
                if (from == RecyclerView.NO_POSITION ||
                    e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout()) return false
                markTapped(from)
                // The row gets a cancel in place of the tap.
                return true
            }
            MotionEvent.ACTION_CANCEL -> mark = RecyclerView.NO_POSITION
        }
        return false
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        if (!pressing) return fromMark(e)
        val moving = e.actionMasked == MotionEvent.ACTION_MOVE
        touch(e)
        return moving
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        // The up that ends a tap on a mark comes here too, with nothing to do.
        if (pressing) touch(e)
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
}
