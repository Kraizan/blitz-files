package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import app.blitzfiles.R

/** On or off: a pill, filled with the accent and the knob at its far end when on. */
class Switch(context: Context, private val on: Boolean) : Drawable() {
    private val knob = context.dp(Style.SWITCH_KNOB).toFloat()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (on) R.color.accent else R.color.outline)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (on) R.color.on_accent else R.color.ink)
    }

    override fun draw(canvas: Canvas) {
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val high = bounds.height().toFloat()
        canvas.drawRoundRect(left, top, bounds.right.toFloat(), bounds.bottom.toFloat(),
            high / 2, high / 2, track)
        val x = if (on) bounds.right - high / 2 else left + high / 2
        canvas.drawCircle(x, top + high / 2, knob / 2, dot)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(filter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
