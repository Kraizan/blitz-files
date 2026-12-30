package app.blitzfiles.design

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.annotation.Px

/** A box whose left side leans in by [left] pixels at the bottom, and right side by [right]. */
fun Path.slanted(
    l: Float, t: Float, r: Float, b: Float, left: Float, right: Float,
) {
    rewind()
    moveTo(l + left, t)
    lineTo(r, t)
    lineTo(r - right, b)
    lineTo(l, b)
    close()
}

/** A flat fill whose ends are cut at the lightning's angle, held in by [insetY] at top and bottom. */
class Slant(
    @ColorInt color: Int,
    private val left: Float,
    private val right: Float,
    @Px private val insetY: Int = 0,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val path = Path()

    override fun onBoundsChange(bounds: Rect) {
        path.slanted(bounds.left.toFloat(), (bounds.top + insetY).toFloat(), bounds.right.toFloat(),
            (bounds.bottom - insetY).toFloat(), left, right)
    }

    override fun draw(canvas: Canvas) = canvas.drawPath(path, paint)

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A fill in the shape [outline] gives a box of the size of the bounds. */
class Outlined(
    @ColorInt private val color: Int, private val outline: Path.(Float, Float) -> Unit,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@Outlined.color }
    private val path = Path()

    // Built as it is drawn, which is only during a press: what it outlines may have changed.
    override fun draw(canvas: Canvas) {
        path.outline(bounds.width().toFloat(), bounds.height().toFloat())
        canvas.drawPath(path, paint)
    }

    /** A share of the colour's own, which a fade must not replace. */
    override fun setAlpha(alpha: Int) {
        paint.alpha = (color ushr 24) * alpha / 255
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
