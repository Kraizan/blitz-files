package app.blitzfiles.view.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp

// The look of browse/FastScroll's thumb, dp.
private const val THUMB_WIDE = 8
private const val THUMB_INSET = 4
private const val LINGER_MS = 1500L

/** The fast-scroll handle, drawn and touched as part of [host]. */
class TextThumb(private val host: View) {
    private val size = host.context.dp(Space.TOUCH)
    private val bar = host.context.dp(THUMB_WIDE).toFloat()
    private val inset = host.context.dp(THUMB_INSET).toFloat()
    private val idle = host.context.getColor(R.color.ink_soft)
    private val active = host.context.getColor(R.color.strong)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = Rect()
    private val exclusion = listOf(area)
    private val none = emptyList<Rect>()
    private val hideLater = Runnable { hide() }
    private var grabbedAt = 0f
    private var y = 0f

    var shown = false
        private set
    var held = false
        private set

    private val track get() = maxOf(1, host.height - size).toFloat()

    private fun left() = if (host.layoutDirection == View.LAYOUT_DIRECTION_RTL) 0 else host.width - size

    /** Shows it at [at], 0 to 1, for a while. */
    fun show(at: Float) {
        if (!held) y = track * at
        shown = true
        exclude()
        host.removeCallbacks(hideLater)
        if (!held) host.postDelayed(hideLater, LINGER_MS)
        host.invalidate()
    }

    fun hide() {
        host.removeCallbacks(hideLater)
        if (!shown) return
        shown = false
        held = false
        host.systemGestureExclusionRects = none
        host.invalidate()
    }

    /** Keeps the system's back gesture off it. */
    private fun exclude() {
        area.set(left(), y.toInt(), left() + size, y.toInt() + size)
        host.systemGestureExclusionRects = exclusion
    }

    fun grab(x: Float, touchY: Float): Boolean {
        if (!shown || x < left() || x > left() + size || touchY < y || touchY > y + size) return false
        held = true
        grabbedAt = touchY - y
        host.removeCallbacks(hideLater)
        return true
    }

    /** Where the drag has put it, 0 to 1. */
    fun drag(touchY: Float): Float {
        y = (touchY - grabbedAt).coerceIn(0f, track)
        host.invalidate()
        return y / track
    }

    fun release() {
        if (!held) return
        held = false
        show(y / track)
    }

    fun draw(canvas: Canvas) {
        if (!shown) return
        val at = if (host.layoutDirection == View.LAYOUT_DIRECTION_RTL) inset else host.width - bar - inset
        paint.color = if (held) active else idle
        canvas.drawRect(at, y, at + bar, y + size, paint)
    }
}
