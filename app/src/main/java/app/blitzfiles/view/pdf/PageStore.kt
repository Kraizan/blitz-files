package app.blitzfiles.view.pdf

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.SparseArray

/** What bitmaps of whole pages may take, in screens and at most in bytes. */
private const val BUDGET_SCREENS = 5
private const val BUDGET_BYTES = 64L shl 20

/** The visible part of a page drawn sharp. [area] is in layout pixels from the page's top left. */
internal class PageTile(val bitmap: Bitmap, val area: RectF, val zoom: Float)

/** The bitmaps there are, and the pages' own sizes. Main thread. */
internal class PageStore {
    val bases = SparseArray<Bitmap>()
    val tiles = SparseArray<PageTile>()
    /** Page widths in points, 0 while not known. */
    var points = IntArray(0)
        private set
    /** Pages that can't be drawn, and stay white. */
    val broken = HashSet<Int>()
    var bytes = 0L
        private set
    private var budget = BUDGET_BYTES

    fun reset(count: Int) {
        clear()
        broken.clear()
        points = IntArray(count)
    }

    fun setView(width: Int, height: Int) {
        budget = minOf(BUDGET_BYTES,
            width.toLong() * height * PdfProtocol.BYTES_PER_PIXEL * BUDGET_SCREENS)
    }

    private fun size(bitmap: Bitmap) =
        bitmap.width.toLong() * bitmap.height * PdfProtocol.BYTES_PER_PIXEL

    fun fits(width: Int, height: Int) =
        bytes + width.toLong() * height * PdfProtocol.BYTES_PER_PIXEL <= budget

    fun putBase(page: Int, bitmap: Bitmap) {
        dropBase(page)
        bases.put(page, bitmap)
        bytes += size(bitmap)
    }

    fun putTile(page: Int, tile: PageTile) {
        dropTile(page)
        tiles.put(page, tile)
        bytes += size(tile.bitmap)
    }

    fun dropTile(page: Int) {
        val tile = tiles.get(page) ?: return
        tiles.remove(page)
        bytes -= size(tile.bitmap)
        tile.bitmap.recycle()
    }

    private fun dropBase(page: Int) {
        val base = bases.get(page) ?: return
        bases.remove(page)
        bytes -= size(base)
        base.recycle()
    }

    /** Frees what isn't near: every page not in [near], and tiles of pages not on screen. */
    fun keep(near: IntArray, first: Int, last: Int) {
        for (i in bases.size() - 1 downTo 0) {
            val page = bases.keyAt(i)
            if (page !in near) dropBase(page)
        }
        for (i in tiles.size() - 1 downTo 0) {
            val page = tiles.keyAt(i)
            if (page !in first..last) dropTile(page)
        }
    }

    /** Makes room for a page on screen by giving up the least wanted others. */
    fun makeRoom(width: Int, height: Int, near: IntArray, first: Int, last: Int) {
        var i = near.size - 1
        while (i >= 0 && !fits(width, height)) {
            if (near[i] !in first..last) dropBase(near[i])
            i--
        }
    }

    fun clearTiles() {
        for (i in tiles.size() - 1 downTo 0) dropTile(tiles.keyAt(i))
    }

    fun clear() {
        clearTiles()
        for (i in bases.size() - 1 downTo 0) dropBase(bases.keyAt(i))
    }
}
