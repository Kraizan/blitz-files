package app.blitzfiles.ops

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.browse.hasPreview
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails

/** A bin row's icon, and over it the file's picture once there is one. */
class RowPicture : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    var icon: Bitmap? = null
    var picture: Thumbnails.Thumb? = null
    /** Nothing is drawn under a selection's mark. */
    var hidden = false

    override fun draw(canvas: Canvas) {
        if (hidden) return
        val made = picture?.bitmap
        canvas.drawBitmap(made ?: icon ?: return, null, bounds, paint)
        if (made != null && picture?.video == true) {
            PlayMark.draw(canvas, bounds.left.toFloat(), bounds.top.toFloat(), bounds.width(),
                bounds.height())
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * The pictures of what is in the recycle bin, read from the files where the bin keeps them, on the
 * list's own queue. The kind comes from the original name. Asked for after the rows are up, for
 * what is on screen and then about two screens ahead, and dropped when the bin goes.
 */
class BinPictures(
    private val list: RecyclerView,
    private val items: () -> List<TrashItem>,
    /** Has the rows on screen take what has arrived. */
    private val arrived: () -> Unit,
) {
    val side = list.context.dp(Space.PICTURE)
    private var forwards = true
    private var posted = false
    private val pass = Runnable {
        posted = false
        load()
    }

    init {
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) forwards = dy > 0
                soon()
            }

            override fun onScrollStateChanged(view: RecyclerView, newState: Int) = soon()
        })
        list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = soon()

            override fun onViewDetachedFromWindow(v: View) =
                Thumbnails.show(this@BinPictures, emptyList(), false)
        })
    }

    fun soon() {
        if (posted) return
        posted = true
        list.post(pass)
    }

    /** Where [item]'s picture is made from, or null if it has none. */
    private fun source(item: TrashItem): String? {
        if (item.kind == TrashKind.FOLDER || !hasPreview(String(item.name(), Charsets.UTF_8))) return null
        val path = String(item.storedAt, Charsets.UTF_8)
        return path.takeIf { it.isNotEmpty() && it.toByteArray().contentEquals(item.storedAt) }
    }

    /** The picture in memory, or null. */
    fun cached(item: TrashItem): Thumbnails.Thumb? =
        source(item)?.let { Thumbnails.cached(it, -1, side) }?.takeIf { it.bitmap != null }

    private fun load() {
        if (!list.isAttachedToWindow) return
        arrived()
        val layout = list.layoutManager as LinearLayoutManager
        val first = layout.findFirstVisibleItemPosition()
        val last = layout.findLastVisibleItemPosition()
        val wants = ArrayList<Thumbnails.Want>()
        if (first >= 0) {
            for (i in first..last) want(i, true, wants)
            for (i in 1..(last - first + 1) * 2) want(if (forwards) last + i else first - i, false, wants)
        }
        Thumbnails.show(this, wants, list.scrollState != RecyclerView.SCROLL_STATE_IDLE)
    }

    private fun want(i: Int, visible: Boolean, into: ArrayList<Thumbnails.Want>) {
        val item = items().getOrNull(i) ?: return
        val path = source(item) ?: return
        // A remembered failure is not asked for again.
        if (Thumbnails.cached(path, -1, side)?.soft == false) return
        val kind = iconFor(String(item.name(), Charsets.UTF_8))
        into.add(Thumbnails.want(path, kind == ICON_VIDEO, side, side, { arrived() }, pdf = kind == ICON_PDF)
            .also { it.visible = visible })
    }
}
