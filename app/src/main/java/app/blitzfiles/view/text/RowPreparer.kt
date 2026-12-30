package app.blitzfiles.view.text

import android.graphics.Paint
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.TabStopSpan
import kotlin.math.ceil

private const val TAB_CHARS = 4
/** Tab stops set on a line that has tabs. */
private const val TAB_STOPS = 32

/**
 * Everything that decides how a row is laid out. A new one for every change; [generation] tells the
 * rows laid out for an older one. The paints are only read once a row has been made with them.
 */
class TextStyleSpec(
    val generation: Int,
    val paint: TextPaint,
    val numberPaint: Paint,
    /** The width text wraps to, or that a line fills at least. */
    val width: Int,
    val wrap: Boolean,
    val numbered: Boolean,
    val table: Boolean,
    /** The widest a table's column gets, the room beside a cell's words, and above and below. */
    val cellMost: Int,
    val cellPadX: Int,
    val cellPadY: Int,
) {
    val lineHeight: Int = paint.fontMetricsInt.let { it.descent - it.ascent }
}

/** A row ready to be drawn. */
class PreparedRow(
    val index: Long,
    val row: TextRow,
    val generation: Int,
    val height: Int,
    /** Plain text only. */
    val layout: StaticLayout?,
    val number: String?,
    val width: Int,
    /** A table's cells as drawn, their widths, and the baseline. */
    val shown: Array<String>,
    val widths: FloatArray,
    val baseline: Float,
) {
    /** What is read out and selected. */
    val text: String get() = if (layout != null) row.cells[0] else row.cells.joinToString(", ")
}

/** Lays out one row, off the main thread. */
class RowPreparer(val spec: TextStyleSpec) {
    fun prepare(index: Long, row: TextRow): PreparedRow =
        if (spec.table) record(index, row) else line(index, row)

    private fun line(index: Long, row: TextRow): PreparedRow {
        val text = withTabStops(row.cells.firstOrNull().orEmpty())
        val desired = if (spec.wrap) 0 else ceil(Layout.getDesiredWidth(text, spec.paint)).toInt()
        // At least the view's width, so that a right-to-left line stands at the right.
        val width = maxOf(1, spec.width, desired)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, spec.paint, width)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .build()
        val number = if (spec.numbered && !row.continued) (row.line + 1).toString() else null
        return PreparedRow(index, row, spec.generation, layout.height, layout, number,
            if (spec.wrap) spec.width else desired, emptyArray(), FloatArray(0), 0f)
    }

    private fun record(index: Long, row: TextRow): PreparedRow {
        val room = (spec.cellMost - 2 * spec.cellPadX).toFloat()
        val shown = Array(row.cells.size) {
            val flat = row.cells[it].replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
            // No more than could be seen is measured.
            TextUtils.ellipsize(flat.take(spec.cellMost), spec.paint, room, TextUtils.TruncateAt.END)
                .toString()
        }
        val widths = FloatArray(shown.size) { spec.paint.measureText(shown[it]) + 2 * spec.cellPadX }
        val height = spec.lineHeight + 2 * spec.cellPadY
        return PreparedRow(index, row, spec.generation, height, null, null, 0, shown, widths,
            (spec.cellPadY - spec.paint.fontMetricsInt.ascent).toFloat())
    }

    private fun withTabStops(text: String): CharSequence {
        if ('\t' !in text) return text
        val step = ceil(spec.paint.measureText(" ") * TAB_CHARS).toInt()
        return SpannableString(text).apply {
            for (i in 1..TAB_STOPS) {
                setSpan(TabStopSpan.Standard(i * step), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }
    }
}
