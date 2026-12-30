package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.util.TypedValue
import app.blitzfiles.home.Face
import app.blitzfiles.home.Ink
import app.blitzfiles.home.Type
import app.blitzfiles.home.Word
import app.blitzfiles.home.unit

/** Measures and draws the [Word]s of the free bar and the map. Main thread. */
class TextInk(private val context: Context) : Ink {
    private val metrics = context.resources.displayMetrics
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum" }

    private fun set(type: Type, text: String) {
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, type.sp, metrics)
        paint.typeface = when (type.face) {
            // A script that the display face lacks takes the bold one.
            Face.DISPLAY -> Fonts.face(context, text)
            Face.BOLD -> Style.BOLD
            Face.MEDIUM -> Style.MEDIUM
            Face.REGULAR -> Style.REGULAR
        }
    }

    override fun width(text: String, type: Type): Float {
        set(type, text)
        return paint.measureText(text) / metrics.density
    }

    override fun ascent(type: Type): Float {
        set(type, "0")
        return -paint.ascent() / metrics.density
    }

    override fun descent(type: Type): Float {
        set(type, "0")
        return paint.descent() / metrics.density
    }

    override fun sp(value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics) / metrics.density

    fun draw(canvas: Canvas, word: Word, color: Int) {
        set(word.type, word.text)
        paint.color = color
        paint.textAlign = if (word.atEnd) Paint.Align.RIGHT else Paint.Align.LEFT
        val x = word.x * metrics.density
        val y = word.baseline * metrics.density
        canvas.drawText(word.text, x, y, paint)
        if (word.unit.isEmpty()) return
        val after = x + paint.measureText(word.text)
        set(word.type.unit, word.unit)
        canvas.drawText(word.unit, after, y, paint)
    }
}
