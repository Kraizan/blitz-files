package app.blitzfiles.preview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import app.blitzfiles.browse.hasPreview
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.design.TypeArt

/**
 * A square for a file in a list that isn't drawn by rows: its thumbnail, or until there is one,
 * and if there can't be, the mark of its kind. It may be given another file.
 */
@SuppressLint("ViewConstructor")
class FilePicture(context: Context, private val art: TypeArt, private val side: Int) :
    View(context), PictureHolder {
    override var held: Thumbnails.Thumb? = null
        private set
    private var mark: Bitmap? = null
    private var want: Thumbnails.Want? = null
    private val room = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [path] is null for what isn't on storage, which has only a mark. */
    fun show(name: String, path: String?, folder: Boolean = false) {
        clear()
        val kind = if (folder) ICON_FOLDER else iconFor(name)
        mark = art.of(kind, name, false)
        if (path == null || folder || !hasPreview(name)) return
        val known = Thumbnails.cached(path, -1, side)
        if (known?.bitmap != null) held = known
        if (known != null && !known.soft) return
        var asked: Thumbnails.Want? = null
        asked = Thumbnails.load(path, kind == ICON_VIDEO, side, side) { thumb ->
            // It may be another file's square by now.
            if (want === asked && thumb.bitmap != null) {
                held = thumb
                invalidate()
            }
        }
        want = asked
    }

    /** Gives up the picture, and the wait for one. */
    fun clear() {
        want?.let(Thumbnails::cancel)
        want = null
        held = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val thumb = held
        val image = thumb?.bitmap
        val shown = image ?: mark ?: return
        // A picture fills the square; a mark stands in its middle.
        val wide = if (image != null) width.toFloat() else shown.width.toFloat()
        val high = if (image != null) height.toFloat() else shown.height.toFloat()
        room.set((width - wide) / 2, (height - high) / 2, (width + wide) / 2, (height + high) / 2)
        canvas.drawBitmap(shown, null, room, null)
        if (thumb?.video == true) PlayMark.draw(canvas, 0f, 0f, width, height)
    }
}
