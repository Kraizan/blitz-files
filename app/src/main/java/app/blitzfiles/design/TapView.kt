package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * A custom-drawn view that is tapped. View posts its click behind the pending frame, which costs a
 * whole frame, so taps are handled here and clicked at once.
 */
abstract class TapView(context: Context) : View(context) {
    /** A finger went down. [onAbort] follows if it wasn't a tap. */
    var onDown: (() -> Unit)? = null
    var onAbort: (() -> Unit)? = null

    /** True while a click or long click from a finger is being handled. */
    var fromTouch = false
        private set
    /** Where that finger last was, on the screen. */
    var fingerX = 0f
        private set
    var fingerY = 0f
        private set

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var tracking = false
    private var longPressed = false
    private val longPress = Runnable {
        if (tracking && touched(::performLongClick)) {
            longPressed = true
            isPressed = false
        }
    }

    private fun touched(click: () -> Boolean): Boolean {
        fromTouch = true
        return try {
            click()
        } finally {
            fromTouch = false
        }
    }

    init {
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        fingerX = event.rawX
        fingerY = event.rawY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                longPressed = false
                drawableHotspotChanged(event.x, event.y)
                isPressed = true
                if (isLongClickable) {
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                onDown?.invoke()
            }
            MotionEvent.ACTION_MOVE ->
                if (tracking && (event.x < -slop || event.y < -slop ||
                        event.x > width + slop || event.y > height + slop)) abort()
            MotionEvent.ACTION_UP -> if (tracking) {
                stopTracking()
                isPressed = false
                if (!longPressed) touched(::performClick)
            }
            MotionEvent.ACTION_CANCEL -> abort()
        }
        return true
    }

    private fun stopTracking() {
        tracking = false
        removeCallbacks(longPress)
    }

    private fun abort() {
        if (!tracking) return
        stopTracking()
        isPressed = false
        onAbort?.invoke()
    }

    override fun onDetachedFromWindow() {
        abort()
        isPressed = false
        super.onDetachedFromWindow()
    }
}
