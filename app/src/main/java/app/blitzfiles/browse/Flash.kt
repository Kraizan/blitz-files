package app.blitzfiles.browse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R

/** How long a file that was gone to stays marked. */
internal const val FLASH_MS = 1600L
/** Of 255: the name shows through. */
private const val FLASH_ALPHA = 72

/** The highlight of a search's matches, over the whole row or cell of one file. */
class Flash(context: Context, private val path: ByteArray) : RecyclerView.ItemDecoration() {
    private val paint = Paint().apply {
        color = context.getColor(R.color.accent)
        alpha = FLASH_ALPHA
    }

    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val row = parent.getChildAt(i) as? FileRow ?: continue
            val listing = row.listing ?: continue
            // By path, so that it stays on its file if the list changes under it.
            if (row.position >= listing.list.count || !listing.path(row.position).contentEquals(path)) {
                continue
            }
            canvas.drawRect(row.left.toFloat(), row.top.toFloat(), row.right.toFloat(),
                row.bottom.toFloat(), paint)
        }
    }
}
