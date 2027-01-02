package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import app.blitzfiles.R

/** A kind's letters, such as APK, where a line icon would stand: as home's file types show it. */
class Lettering(context: Context, private val mark: String) : Drawable() {
    private val paint = context.textPaint(TextStyle.ACTION, R.color.accent).apply {
        typeface = Style.BOLD
        textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) = canvas.drawText(mark, bounds.exactCenterX(),
        bounds.exactCenterY() - (paint.ascent() + paint.descent()) / 2, paint)

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }

    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
