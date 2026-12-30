package app.blitzfiles.search

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp

/** "Similar names" over the first of the results that only look like what was typed. */
class SimilarHeading(private val context: Context, private val listing: () -> Listing) :
    RecyclerView.ItemDecoration() {
    private val paint by lazy(LazyThreadSafetyMode.NONE) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, Style.DETAIL,
                context.resources.displayMetrics)
            typeface = Style.BOLD
            color = context.getColor(R.color.ink_soft)
        }
    }

    private fun heads(view: View, parent: RecyclerView): Boolean {
        val at = listing().similarFrom
        return at >= 0 && parent.getChildAdapterPosition(view) == at
    }

    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State,
    ) {
        val high = if (heads(view, parent)) (paint.fontSpacing + context.dp(Space.MID)).toInt() else 0
        outRect.set(0, high, 0, 0)
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        if (listing().similarFrom < 0) return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (!heads(child, parent)) continue
            canvas.drawText(context.getString(R.string.similar_names),
                context.dp(Space.EDGE).toFloat(),
                child.top + child.translationY - context.dp(Space.TIGHT) - paint.descent(), paint)
        }
    }
}
