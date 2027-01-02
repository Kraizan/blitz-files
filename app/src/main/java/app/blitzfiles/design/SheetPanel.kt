package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ScrollView
import app.blitzfiles.R


/**
 * What a sheet holds. Dragged down from its top, it follows the finger, and goes if let go far
 * enough down; [onLeaving] is then told at once, and [onGone] when it is off the screen.
 */
@SuppressLint("ViewConstructor")
internal class SheetPanel(
    context: Context,
    private val onLeaving: () -> Unit,
    private val onGone: () -> Unit,
) : ScrollView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.outline)
    }
    private val cover = Paint().apply { color = context.getColor(R.color.surface) }
    private var downY = 0f
    private var startY = 0f
    private var dragging = false
    private var leaving = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (leaving) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Motion.hold()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Motion.release()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun arm(event: MotionEvent) {
        downY = event.rawY
        startY = translationY
        dragging = false
    }

    private fun pulls(event: MotionEvent) = scrollY == 0 && event.rawY - downY > slop

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) arm(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && pulls(event)) dragging = true
        return dragging || super.onInterceptTouchEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> arm(event)
            MotionEvent.ACTION_MOVE -> {
                if (pulls(event)) dragging = true
                if (dragging) {
                    translationY = maxOf(0f, startY + event.rawY - downY - slop)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                dragging = false
                if (translationY > height * Motion.SHEET_DISMISS) leave() else back()
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                back()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun back() = Motion.settle(this, false, Motion.SHEET)

    private fun leave() {
        leaving = true
        onLeaving()
        Motion.forget(this)
        Motion.track("sheetAway", Motion.SHEET)
        if (!Motion.on) return onGone()
        animate().translationY(height.toFloat()).setDuration(Motion.SHEET)
            .setInterpolator(Motion.ease).withEndAction(onGone).start()
    }

    override fun onDetachedFromWindow() {
        Motion.forget(this)
        super.onDetachedFromWindow()
    }

    /** Holds the buttons at the foot of the sheet while there is more below them. */
    private fun pin() {
        val content = getChildAt(0) as? ViewGroup ?: return
        val buttons = content.findViewWithTag<View>(STICKY) ?: return
        val foot = scrollY + height - paddingBottom
        buttons.translationY = minOf(0, foot - (content.top + buttons.bottom)).toFloat()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        pin()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        pin()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        // Nothing shows below buttons that are held.
        val content = getChildAt(0) as? ViewGroup
        if (content?.findViewWithTag<View>(STICKY)?.translationY?.let { it < 0 } == true) {
            canvas.drawRect(0f, (scrollY + height - paddingBottom).toFloat(), width.toFloat(),
                (scrollY + height).toFloat(), cover)
        }
        val wide = context.dp(Frame.HANDLE_WIDE)
        val tall = context.dp(Frame.HANDLE_HIGH).toFloat()
        // Covers what has scrolled up to the handle.
        if (scrollY > 0) {
            val round = context.dp(Radius.SHEET).toFloat()
            val top = scrollY.toFloat()
            val foot = scrollY + context.dp(Frame.CLEARANCE).toFloat()
            canvas.drawRoundRect(0f, top, width.toFloat(), foot, round, round, cover)
            canvas.drawRect(0f, top + round, width.toFloat(), maxOf(top + round, foot), cover)
        }
        val top = scrollY + context.dp(Frame.HANDLE_AT).toFloat()
        canvas.drawRoundRect((width - wide) / 2f, top, (width + wide) / 2f, top + tall,
            tall / 2, tall / 2, handle)
    }
}
