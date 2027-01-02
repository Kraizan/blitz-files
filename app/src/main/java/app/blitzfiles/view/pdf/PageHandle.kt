package app.blitzfiles.view.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp

/**
 * The bar at the right that jumps through the pages, with the look of the lists' fast scroll.
 * [dragged] gets how far down the track it is, 0 to 1. Its host places it by [translationY].
 */
@SuppressLint("ViewConstructor")
internal class PageHandle(
    context: Context,
    private val track: () -> Float,
    private val dragged: (Float) -> Unit,
    private val released: () -> Unit,
) : View(context) {
    private val idle = context.getColor(R.color.viewer_ink_soft)
    private val held = context.getColor(R.color.viewer_accent)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wide = context.dp(Style.THUMB_WIDE).toFloat()
    private val inset = context.dp(Style.THUMB_INSET).toFloat()
    private val touchArea = Rect()
    private val exclusion = listOf(touchArea)
    private var downY = 0f
    private var startY = 0f

    var dragging = false
        private set

    init {
        contentDescription = context.getString(R.string.pdf_page_handle)
        // The pages have their own scroll actions and say where they are.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val left = width - wide - inset
        paint.color = if (dragging) held else idle
        canvas.drawRoundRect(left, 0f, left + wide, height.toFloat(), wide / 2, wide / 2, paint)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // Keeps the system's back gesture off the handle.
        touchArea.set(0, 0, width, height)
        systemGestureExclusionRects = exclusion
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                dragging = true
                downY = event.rawY
                startY = translationY
                invalidate()
                dragged(translationY / track())
            }
            MotionEvent.ACTION_MOVE -> {
                translationY = (startY + event.rawY - downY).coerceIn(0f, track())
                dragged(translationY / track())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                invalidate()
                released()
            }
        }
        return true
    }
}
