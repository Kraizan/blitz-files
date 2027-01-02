package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.core.Perf

/** The selection mark: how far it slides in, and its tick, dp. */
private const val MARK_TRAVEL = 16
private const val TICK = 22
/**
 * The selection mark over a picture: a rounded accent tile with a tick, that takes the picture's
 * place and slides in from the leading side.
 */
class SelectionMark(context: Context, box: Int = Space.PICTURE, tickSize: Int = TICK) {
    private val side = context.dp(box).toFloat()
    private val travel = context.dp(MARK_TRAVEL)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
    }
    private val round = context.dp(Radius.MARK).toFloat()
    private val tick = context.icon(R.drawable.ic_check, R.color.on_accent).apply {
        val size = context.dp(tickSize)
        val at = (context.dp(box) - size) / 2
        setBounds(at, at, at + size, at + size)
    }

    /** [progress] goes from 0, not yet there, to 1. [left] is where it rests. */
    fun draw(canvas: Canvas, view: View, left: Float, top: Float, progress: Float) {
        val from = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) travel else -travel
        val alpha = (255 * progress).toInt()
        fill.alpha = alpha
        tick.alpha = alpha
        canvas.save()
        canvas.translate(left + (1 - progress) * from, top)
        canvas.drawRoundRect(0f, 0f, side, side, round, round, fill)
        tick.draw(canvas)
        canvas.restore()
    }

    val blockHeight get() = side

    companion object {
        /** How far in a mark that started at [since] has come. Still if animations are off. */
        fun progress(since: Long): Float {
            if (since == 0L || !Motion.on) return 1f
            return ((Perf.now() - since) / 1e6f / Motion.MARK).coerceIn(0f, 1f)
        }
    }
}
