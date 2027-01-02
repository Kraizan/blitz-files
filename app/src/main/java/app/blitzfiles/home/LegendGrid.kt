package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp

/** The most columns the legend has. */
private const val COLUMNS = 3

/**
 * The storage legend: its entries in as many columns as let each be read on one line, whatever
 * its numbers and the text size. Columns are alike while they fit, else as wide as their words.
 */
@SuppressLint("ViewConstructor")
internal class LegendGrid(context: Context, entries: List<View>) : ViewGroup(context) {
    private val gap = context.dp(Space.SMALL)
    private val starts = IntArray(COLUMNS)
    private var columns = COLUMNS

    init {
        entries.forEach(::addView)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) getChildAt(i).measure(free, free)
        val natural = IntArray(childCount) { getChildAt(it).measuredWidth }
        var widths = IntArray(0)
        for (count in COLUMNS downTo 1) {
            columns = count
            widths = IntArray(count) { column ->
                (column until childCount step count).maxOf { natural[it] }
            }
            if (widths.sum() + gap * (count - 1) <= width) break
        }
        val alike = width / columns
        if (widths.all { it <= alike }) widths.fill(alike)
        val spare = maxOf(0, width - widths.sum())
        var x = 0
        for (column in 0 until columns) {
            starts[column] = x
            x += widths[column] + if (columns > 1) spare / (columns - 1) else 0
        }
        var height = 0
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            nearer(child, i / columns, (childCount - 1) / columns)
            val own = minOf(widths[i % columns], width)
            child.measure(MeasureSpec.makeMeasureSpec(own, MeasureSpec.EXACTLY), free)
            line = maxOf(line, child.measuredHeight)
            if (i % columns == columns - 1 || i == childCount - 1) {
                height += line
                line = 0
            }
        }
        setMeasuredDimension(width, height)
    }

    /**
     * Each entry is as high as a finger needs, which is much more than its words. The first line's
     * words stand near its foot and the last line's near its head, so the lines read as one
     * legend. Padding does it, not gravity: the square is centred between the paddings.
     */
    private fun nearer(child: View, line: Int, last: Int) {
        val text = child as? TextView ?: return
        val words = text.layout?.height ?: return
        val spare = maxOf(0, text.minHeight - words)
        var above = spare / 2
        if (last > 0 && line == 0) above = maxOf(0, spare - context.dp(Space.TIGHT))
        if (last > 0 && line == last) above = minOf(spare, context.dp(Space.SMALL))
        if (text.paddingTop != above || text.paddingBottom != spare - above) {
            text.setPadding(0, above, 0, spare - above)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val start = starts[i % columns]
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) r - l - start - child.measuredWidth
                else start
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            line = maxOf(line, child.measuredHeight)
            if (i % columns == columns - 1) {
                y += line
                line = 0
            }
        }
    }
}
