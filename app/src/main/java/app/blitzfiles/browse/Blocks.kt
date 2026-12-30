package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.text.format.Formatter
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.spPx

/** Between blocks, the lean of their cuts, and the strip's least height, dp. */
private const val BLOCK_GAP = 3
private const val BLOCK_CUT = 6
private const val STRIP_HIGH = 28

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
 * A folder's shares side by side in their colours, cut at the lightning's angle: a strip under its
 * title. Its height is the same with nothing to show.
 */
@SuppressLint("ViewConstructor")
class Blocks(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val full = context.spPx(Style.SMALL)
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = full
        typeface = Style.BOLD
    }
    private val path = Path()
    private val gap = context.dp(BLOCK_GAP)
    private val pad = context.dp(Space.EDGE)
    private val cut = context.dp(BLOCK_CUT).toFloat()

    var parts = emptyList<Part>()
        set(value) {
            field = value
            contentDescription = value.joinToString(", ") { "${it.label} ${it.size}" }
            importantForAccessibility =
                if (value.isEmpty()) IMPORTANT_FOR_ACCESSIBILITY_NO
                else IMPORTANT_FOR_ACCESSIBILITY_YES
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            maxOf(context.dp(STRIP_HIGH), name.fontSpacing.toInt() + context.dp(Space.MID)))
    }

    override fun onDraw(canvas: Canvas) {
        if (parts.isEmpty()) return
        val room = (width - gap * (parts.size - 1)).toFloat()
        // Each at least as wide as its name and the slant before it, so that every block is
        // named; the text is set smaller where the names don't fit, and the rest is shared by
        // size. A size is written only where there is room for it too.
        val around = parts.indices.map { i ->
            (if (i == 0) pad else context.dp(Space.MID) + cut.toInt() / 2) + context.dp(Space.SMALL)
        }
        name.textSize = full
        val wanted = parts.sumOf { name.measureText(it.label).toDouble() }.toFloat()
        val free = room - around.sum()
        if (wanted > free && free > 0) name.textSize = full * free / wanted
        // A pixel to spare, for widths that don't scale exactly.
        val least = parts.mapIndexed { i, part -> name.measureText(part.label) + around[i] + 1 }
        val spare = maxOf(0f, room - least.sum())
        val squeeze = minOf(1f, room / least.sum())
        val total = parts.sumOf { it.bytes }.toFloat()
        var x = 0f
        parts.forEachIndexed { i, part ->
            val wide = least[i] * squeeze + spare * part.bytes / total
            val end = if (i == parts.lastIndex) width.toFloat() else x + wide
            val tone = Tone.of(part.kind)
            fill.color = context.getColor(tone.fill)
            path.rewind()
            path.moveTo(if (i == 0) x else x + cut, 0f)
            path.lineTo(if (i == parts.lastIndex) end else end + cut, 0f)
            path.lineTo(end, height.toFloat())
            path.lineTo(x, height.toFloat())
            path.close()
            canvas.drawPath(path, fill)
            name.color = context.getColor(tone.on)
            // The first at the page's edge, the others clear of their slant.
            // Past the slant by the same as from a straight edge.
            val from = x + if (i == 0) pad else context.dp(Space.MID) + cut.toInt() / 2
            val fits = end - from - context.dp(Space.SMALL)
            // The size goes before a word is cut; with no room for the name, nothing is written.
            val whole = "${part.label} ${part.size}"
            val words = if (name.measureText(whole) <= fits) whole else part.label
            if (name.measureText(words) <= fits) {
                canvas.drawText(words, from, (height - name.ascent() - name.descent()) / 2, name)
            }
            x = end + gap
        }
    }
}
