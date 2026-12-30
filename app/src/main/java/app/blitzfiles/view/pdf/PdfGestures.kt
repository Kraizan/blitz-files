package app.blitzfiles.view.pdf

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller

private const val ZOOM_MS = 200L
/** Far more than any fling: the viewport's own edges stop it. */
private const val UNBOUNDED = Int.MAX_VALUE / 2

/** Pinch, double tap, pan and fling on the [Viewport]. The view calls [computeScroll]. */
internal class PdfGestures(
    private val host: View,
    private val view: Viewport,
    private val moved: () -> Unit,
    private val rested: () -> Unit,
    private val tapped: () -> Unit,
) {
    private val scroller = OverScroller(host.context)
    private var flungX = 0
    private var flungY = 0
    private var animator: ValueAnimator? = null
    private var touching = false

    /** Nothing is touching or moving the pages. */
    val still get() = !touching && scroller.isFinished && animator == null

    private val scale = ScaleGestureDetector(host.context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                view.zoomTo(view.zoom * detector.scaleFactor, detector.focusX, detector.focusY)
                moved()
                return true
            }
        }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(host.context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            // The detector follows the middle of all fingers, so this also pans a pinch.
            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float,
            ): Boolean {
                view.pan(distanceX, distanceY)
                moved()
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float,
            ): Boolean {
                flungX = 0
                flungY = 0
                scroller.fling(0, 0, -velocityX.toInt(), -velocityY.toInt(),
                    -UNBOUNDED, UNBOUNDED, -UNBOUNDED, UNBOUNDED)
                host.postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                tapped()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoomSmoothly(if (view.zoom > 1.05f) 1f else Viewport.DOUBLE_TAP_ZOOM, e.x, e.y)
                return true
            }
        }).apply { setIsLongpressEnabled(false) }

    fun touch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            stop()
            touching = true
        }
        scale.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            touching = false
            if (still) rested()
        }
    }

    fun computeScroll() {
        if (scroller.isFinished) return
        if (scroller.computeScrollOffset()) {
            val dx = scroller.currX - flungX
            val dy = scroller.currY - flungY
            flungX = scroller.currX
            flungY = scroller.currY
            val x = view.x
            val y = view.y
            view.pan(dx.toFloat(), dy.toFloat())
            // Against an edge there is nothing left to do.
            if ((dx != 0 || dy != 0) && x == view.x && y == view.y) scroller.forceFinished(true)
            moved()
        }
        if (!scroller.isFinished) host.postInvalidateOnAnimation()
        else if (still) rested()
    }

    fun stop() {
        scroller.forceFinished(true)
        animator?.cancel()
    }

    /** With the system's animations off, this jumps to the end. */
    private fun zoomSmoothly(to: Float, x: Float, y: Float) {
        animator?.cancel()
        val zooming = ValueAnimator.ofFloat(view.zoom, to).apply {
            duration = ZOOM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                view.zoomTo(it.animatedValue as Float, x, y)
                moved()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animator = null
                    if (still) rested()
                }
            })
        }
        // Set first: with animations off, it ends inside start().
        animator = zooming
        zooming.start()
    }
}
