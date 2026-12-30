package app.blitzfiles.view

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import app.blitzfiles.view.media.VideoPane
import kotlin.math.hypot

/**
 * Holds the video over its picture. Taps are the video's; a drag or a second finger is handed to
 * [under], the stage, from where it began.
 */
@SuppressLint("ViewConstructor")
class VideoSlot(context: Context, val pane: VideoPane, private val under: View) :
    FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var down: MotionEvent? = null

    init {
        addView(pane, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun place(box: Box) {
        val params = layoutParams as LayoutParams
        val width = box.width.toInt()
        val height = box.height.toInt()
        val left = box.left.toInt()
        val top = box.top.toInt()
        if (params.width == width && params.height == height && params.leftMargin == left &&
            params.topMargin == top) return
        params.width = width
        params.height = height
        params.leftMargin = left
        params.topMargin = top
        layoutParams = params
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        // Alone, it fills the frame and there is no stage to hand anything to.
        if (under.visibility != VISIBLE) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            down?.recycle()
            down = MotionEvent.obtain(event)
            return false
        }
        val start = down ?: return false
        val drag = event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
            hypot(event.x - start.x, event.y - start.y) > slop
        if (!drag) return false
        forward(start)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (down == null) return false
        forward(event)
        return true
    }

    private fun forward(event: MotionEvent) {
        val moved = MotionEvent.obtain(event)
        moved.offsetLocation(left.toFloat(), top.toFloat())
        under.onTouchEvent(moved)
        moved.recycle()
    }
}
