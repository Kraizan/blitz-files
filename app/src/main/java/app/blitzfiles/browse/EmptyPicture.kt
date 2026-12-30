package app.blitzfiles.browse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Fonts

/** The box the pictures are drawn in, and how wide they stand, dp. */
private const val WIDE = 120f
private const val HIGH = 106f
const val PICTURE_WIDE = 136
const val PICTURE_HIGH = PICTURE_WIDE * 106 / 120
/** The middle of the front sheet, where its sign is cut. */
private const val MID_X = 53f
private const val MID_Y = 64f
/** A drawable sign's side: what is drawn of it is about 40 high. */
private const val SIGN = 56f
/** Letters' size, and the widest they get. */
private const val LETTERS = 28f
private const val LETTERS_WIDE = 58f

enum class Shape { BIN, FOLDER, SEARCH, SHEETS }

/**
 * An empty place's picture, as the app's icon is made: flat, violet behind and yellow in front.
 * What is cut out of it shows the ground. Only for the eye.
 */
class EmptyPicture(context: Context) : View(context) {
    private fun paint(color: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) }

    private val back = paint(R.color.fill_video)
    private val front = paint(R.color.spark)
    private val cut = paint(R.color.background)
    private var shape = Shape.FOLDER
    private var glyph = 0
    private var letters: String? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** On [Shape.SHEETS]: [glyph], a drawable, or [letters]; with neither, a plain file. */
    fun show(shape: Shape, glyph: Int, letters: String?) {
        this.shape = shape
        this.glyph = glyph
        this.letters = letters
        invalidate()
    }

    private fun path(vararg points: Int) = Path().apply {
        moveTo(points[0].toFloat(), points[1].toFloat())
        for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
        close()
    }

    private fun Canvas.line(x0: Int, y0: Int, x1: Int, y1: Int, wide: Float, paint: Paint) {
        paint.strokeWidth = wide
        drawLine(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), paint)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / WIDE, height / HIGH)
        when (shape) {
            Shape.BIN -> {
                // The handle, the lid and the body; two strokes are cut from the body.
                canvas.drawPath(path(50, 6, 76, 6, 74, 16, 48, 16), back)
                canvas.drawPath(path(24, 18, 100, 18, 97, 30, 21, 30), back)
                canvas.drawPath(path(27, 36, 93, 36, 79, 100, 31, 100), front)
                canvas.line(52, 50, 49, 86, 6f, cut)
                canvas.line(70, 50, 64, 86, 6f, cut)
            }
            Shape.FOLDER -> {
                canvas.drawPath(path(14, 18, 48, 18, 58, 32, 96, 32, 96, 60, 14, 60), back)
                canvas.drawPath(path(22, 40, 112, 40, 98, 98, 8, 98), front)
            }
            Shape.SEARCH -> {
                canvas.drawPath(path(79, 62, 106, 93, 94, 103, 67, 72), back)
                front.style = Paint.Style.STROKE
                front.strokeWidth = 11f
                canvas.drawCircle(52f, 44f, 28.5f, front)
            }
            Shape.SHEETS -> {
                canvas.drawPath(path(34, 10, 112, 10, 96, 74, 18, 74), back)
                canvas.drawPath(path(22, 30, 100, 30, 84, 98, 6, 98), front)
                sign(canvas)
            }
        }
    }

    /** What says which kind of file, cut into the front sheet. */
    private fun sign(canvas: Canvas) {
        val word = letters
        if (word != null) {
            cut.typeface = Fonts.face(context, word)
            cut.textAlign = Paint.Align.CENTER
            cut.textSize = LETTERS
            val wide = cut.measureText(word)
            if (wide > LETTERS_WIDE) cut.textSize *= LETTERS_WIDE / wide
            canvas.drawText(word, MID_X, MID_Y - (cut.ascent() + cut.descent()) / 2, cut)
        } else if (glyph == PLAY) {
            canvas.drawPath(path(40, 44, 72, 64, 40, 84), cut)
        } else if (glyph != 0) {
            val icon = context.getDrawable(glyph)!!.mutate()
            icon.setTint(cut.color)
            canvas.save()
            canvas.translate(MID_X - SIGN / 2, MID_Y - SIGN / 2)
            // In its own units times a scale, so that it stays sharp.
            icon.setBounds(0, 0, SIGN.toInt(), SIGN.toInt())
            icon.draw(canvas)
            canvas.restore()
        } else {
            cut.style = Paint.Style.STROKE
            cut.strokeWidth = 5f
            cut.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path(40, 44, 58, 44, 68, 54, 68, 84, 40, 84), cut)
            canvas.drawLines(floatArrayOf(57f, 45f, 57f, 55f, 57f, 55f, 67f, 55f), cut)
            cut.style = Paint.Style.FILL
        }
    }

    companion object {
        /** A sign that is drawn here. */
        const val PLAY = -1
    }
}
