package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.format.Formatter
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Space
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.dp
import app.blitzfiles.design.kindColor
import app.blitzfiles.design.textPaint

/** The strip's least height, and a colour's square and its corner, dp. */
private const val STRIP_HIGH = 28
private const val SQUARE = 8

/** One kind's share: what it is called and how much it takes. */
class Part(val kind: Int, val label: String, val size: String, val bytes: Long)

private val LABELS = intArrayOf(0, R.string.other, R.string.audio, R.string.images, R.string.videos,
    R.string.documents, R.string.apps, R.string.zip, R.string.pdf, R.string.sheets)

/**
 * The largest kinds in [bytes], which is indexed by the ICON_ constants: three at most, the last
 * standing for everything else if there are more.
 */
fun parts(context: Context, bytes: LongArray): List<Part> {
    fun part(kind: Int, label: Int, size: Long) = Part(kind, context.getString(label),
        Formatter.formatShortFileSize(context, size), size)
    val kinds = (1 until bytes.size).filter { bytes[it] > 0 }.sortedByDescending { bytes[it] }
    if (kinds.size <= 3) return kinds.map { part(it, LABELS[it], bytes[it]) }
    return kinds.take(2).map { part(it, LABELS[it], bytes[it]) } +
        part(ICON_FILE, R.string.the_rest, kinds.drop(2).sumOf { bytes[it] })
}

/**
 * A folder's largest kinds under its title, each with its colour: a legend in one line. Its
 * height is the same with nothing to show.
 */
@SuppressLint("ViewConstructor")
class Blocks(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = context.textPaint(TextStyle.LABEL)
    private val full = text.textSize
    private var colors = IntArray(0)

    var parts = emptyList<Part>()
        set(value) {
            field = value
            colors = IntArray(value.size) { context.getColor(kindColor(value[it].kind)) }
            contentDescription = value.joinToString(", ") { "${it.label} ${it.size}" }
            importantForAccessibility =
                if (value.isEmpty()) IMPORTANT_FOR_ACCESSIBILITY_NO
                else IMPORTANT_FOR_ACCESSIBILITY_YES
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            maxOf(context.dp(STRIP_HIGH), text.fontSpacing.toInt() + context.dp(Space.SMALL)))
    }

    override fun onDraw(canvas: Canvas) {
        if (parts.isEmpty()) return
        val square = context.dp(SQUARE).toFloat()
        val corner = context.dp(Radius.DOT).toFloat()
        val mark = square + context.dp(Space.TIGHT)
        val apart = context.dp(Space.MID).toFloat()
        val room = width - context.dp(Space.EDGE) * 2 - parts.size * mark - (parts.size - 1) * apart
        text.textSize = full
        // Sizes go before names are made smaller.
        var sized = true
        var wide = 0f
        for (part in parts) wide += text.measureText(part.label) + text.measureText(" " + part.size)
        if (wide > room) {
            sized = false
            wide = 0f
            for (part in parts) wide += text.measureText(part.label)
            if (wide > room) text.textSize = full * room / wide
        }
        val baseline = (height - text.ascent() - text.descent()) / 2
        var x = context.dp(Space.EDGE).toFloat()
        for (i in parts.indices) {
            fill.color = colors[i]
            canvas.drawRoundRect(x, (height - square) / 2, x + square, (height + square) / 2,
                corner, corner, fill)
            x += mark
            canvas.drawText(parts[i].label, x, baseline, text)
            x += text.measureText(parts[i].label)
            if (sized) {
                canvas.drawText(" ", x, baseline, text)
                x += text.measureText(" ")
                canvas.drawText(parts[i].size, x, baseline, text)
                x += text.measureText(parts[i].size)
            }
            x += apart
        }
    }
}
