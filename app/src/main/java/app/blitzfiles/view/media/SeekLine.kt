package app.blitzfiles.view.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.slanted

/** How far a skip goes, by double tap or screen reader. */
const val SKIP_MS = 10_000

/** The handle's width, and its height over the line's, dp. */
private const val HANDLE_WIDE = 6
private const val HANDLE_OVER = 5

/**
 * A slanted position line, 48dp to touch. The line is [thick] dp, centred, or with [foot] that
 * many dp above the bottom. It drives [playback] itself.
 */
@SuppressLint("ViewConstructor")
class SeekLine(
    context: Context,
    private val playback: Playback,
    private val thick: Int,
    private val foot: Int?,
    @ColorRes playedColor: Int,
    @ColorRes trackColor: Int,
) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(trackColor) }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(playedColor) }
    private val shape = Path()
    private val handle = context.dp(HANDLE_WIDE).toFloat()
    private var position = 0
    private var duration = 0

    init {
        contentDescription = context.getString(R.string.media_position)
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    /** Takes the player's position, unless a finger is setting it. */
    fun update() {
        if (playback.scrubbing) return
        show(playback.positionMs, playback.durationMs)
    }

    private fun show(at: Int, length: Int) {
        if (at == position && length == duration) return
        position = at
        duration = length
        stateDescription = context.getString(R.string.media_time_of, clock(at), clock(length))
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(Space.TOUCH))
    }

    override fun onDraw(canvas: Canvas) {
        val high = context.dp(thick).toFloat()
        val bottom = if (foot == null) (height + high) / 2 else (height - context.dp(foot)).toFloat()
        val top = bottom - high
        val left = handle
        val right = width - handle
        val lean = high * Style.TAN
        shape.slanted(left - lean / 2, top, right + lean / 2, bottom, lean, lean)
        // Leaning as the handle does: the top is to the right.
        canvas.drawPath(shape, track)
        val at = left + (right - left) * played(position, duration)
        shape.slanted(left - lean / 2, top, at + lean / 2, bottom, lean, lean)
        canvas.drawPath(shape, done)
        val over = context.dp(HANDLE_OVER).toFloat()
        val tall = high + over * 2
        val cut = tall * Style.TAN
        shape.slanted(at - (handle + cut) / 2, top - over, at + (handle + cut) / 2, bottom + over,
            cut, cut)
        canvas.drawPath(shape, done)
    }

    private fun asked(x: Float) = seekAt(x, handle, width - handle, duration)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (duration <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                playback.scrubbing = true
                val to = asked(event.x)
                show(to, duration)
                playback.seek(to, exact = false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // A cancelled touch carries no place worth going to.
                val to = if (event.actionMasked == MotionEvent.ACTION_UP) asked(event.x) else position
                playback.seek(to)
                playback.scrubbing = false
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        playback.scrubbing = false
        super.onDetachedFromWindow()
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.SeekBar"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, duration.toFloat(), position.toFloat())
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> playback.skip(SKIP_MS)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> playback.skip(-SKIP_MS)
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val value = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)
                    ?: return false
                playback.seek(value.toInt())
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}
