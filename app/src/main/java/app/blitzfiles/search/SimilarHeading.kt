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

/**
 * "Similar names" over the first of the results that only look like what was typed, and "Inside
 * PDFs" over the first of those found by what is in them.
 */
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

    /** The words over [view], or 0. */
    private fun heads(view: View, parent: RecyclerView): Int {
        val listing = listing()
        val inside = listing.inside?.from ?: -1
        val similar = listing.similarFrom
        if (inside < 0 && similar < 0) return 0
        return when (parent.getChildAdapterPosition(view)) {
            RecyclerView.NO_POSITION -> 0
            inside -> R.string.inside_pdfs
            similar -> R.string.similar_names
            else -> 0
        }
    }

    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State,
    ) {
        val high = if (heads(view, parent) != 0) (paint.fontSpacing + context.dp(Space.MID)).toInt() else 0
        outRect.set(0, high, 0, 0)
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val listing = listing()
        if (listing.similarFrom < 0 && listing.inside == null) return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val words = heads(child, parent)
            if (words == 0) continue
            canvas.drawText(context.getString(words),
                context.dp(Space.EDGE).toFloat(),
                child.top + child.translationY - context.dp(Space.TIGHT) - paint.descent(), paint)
        }
    }
}
