package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * A [row] that scrolls sideways, with no bar. It starts at the screen's edge and keeps [end] dp
 * after what is last.
 */
@SuppressLint("ViewConstructor")
class SidewaysRow(context: Context, end: Int = Space.EDGE) : HorizontalScrollView(context) {
    val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(end), 0)
    }

    init {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }

    /** Adds a chip as large as it asks, and [gap] dp after it. */
    fun addChip(chip: View, gap: Int = Space.SMALL) = row.addView(chip, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { marginEnd = context.dp(gap) })
}
