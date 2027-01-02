package app.blitzfiles.browse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Style
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.textPaint

/** The picture's side, and the mark's inside it, dp. */
const val PICTURE_SIDE = 88
private const val MARK = 40

enum class Shape { BIN, FOLDER, SEARCH, SHEETS }

/** An empty place's picture: its mark in the accent on a quiet disc. Only for the eye. */
class EmptyPicture(context: Context) : View(context) {
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.surface_high)
    }
    private val word = context.textPaint(TextStyle.SUBJECT_LARGE, R.color.accent).apply {
        typeface = Style.BOLD
        textAlign = Paint.Align.CENTER
    }
    private var mark = context.icon(R.drawable.ic_folder, R.color.accent)
    private var letters: String? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** On [Shape.SHEETS]: [glyph], a drawable, or [letters]; with neither, a plain file. */
    fun show(shape: Shape, glyph: Int, letters: String?) {
        this.letters = letters
        val id = when (shape) {
            Shape.BIN -> R.drawable.ic_delete
            Shape.FOLDER -> R.drawable.ic_folder
            Shape.SEARCH -> R.drawable.ic_search
            Shape.SHEETS -> if (glyph != 0) glyph else R.drawable.ic_document
        }
        mark = context.icon(id, R.color.accent)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val middle = width / 2f
        canvas.drawCircle(middle, height / 2f, minOf(width, height) / 2f, disc)
        val text = letters
        if (text != null) {
            canvas.drawText(text, middle, height / 2f - (word.ascent() + word.descent()) / 2, word)
            return
        }
        val side = minOf(context.dp(MARK), height / 2)
        val left = (width - side) / 2
        val top = (height - side) / 2
        mark.setBounds(left, top, left + side, top + side)
        mark.draw(canvas)
    }
}
