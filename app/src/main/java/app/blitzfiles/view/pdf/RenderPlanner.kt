package app.blitzfiles.view.pdf

import android.graphics.RectF
import kotlin.math.abs

/** Pages kept ready beyond those on screen. */
private const val AHEAD = 2
private const val BEHIND = 1
/** A whole page this much less sharp than the screen gets a tile over it. */
private const val SHARP_ENOUGH = 1.01f

/** The next thing to ask of the document. */
internal sealed class PdfJob {
    class Sizes(val from: Int, val count: Int) : PdfJob()
    class Base(val spec: PdfSpec) : PdfJob()
    class Tile(val spec: PdfSpec, val area: RectF, val zoom: Float) : PdfJob()
}

/**
 * Picks one job at a time from what is on screen now, so that what has scrolled away is never
 * started: sizes of pages on screen, those pages, sharp parts once still, then pages near.
 */
internal class RenderPlanner(
    private val layout: PageLayout, private val view: Viewport, private val store: PageStore,
) {
    fun next(forward: Boolean, still: Boolean): PdfJob? {
        if (layout.count == 0 || view.width <= 0 || view.height <= 0) return null
        val first = layout.pageAt(view.y)
        val last = layout.pageAt(view.bottom - 1)
        val near = RenderMaths.order(first, last, layout.count, forward, AHEAD, BEHIND)
        store.keep(near, first, last)
        for (page in near) {
            val shown = page in first..last
            // Sharp parts of what is on screen come before what is only near.
            if (!shown && still) sharpen(first, last)?.let { return it }
            if (!layout.known(page)) return sizesFrom(page, forward)
            if (store.bases.get(page) != null || page in store.broken) continue
            val points = store.points[page]
            if (points <= 0) continue
            val size = RenderMaths.baseSize(view.width, view.height, layout.shape(page))
            if (shown) store.makeRoom(size[0], size[1], near, first, last)
            else if (!store.fits(size[0], size[1])) continue
            return PdfJob.Base(PdfSpec(page, size[0], size[1], size[0].toFloat() / points, 0f, 0f))
        }
        return if (still) sharpen(first, last) else null
    }

    private fun sizesFrom(page: Int, forward: Boolean): PdfJob {
        val from = if (forward) page else maxOf(0, page - PdfProtocol.SIZE_BATCH + 1)
        return PdfJob.Sizes(from, minOf(PdfProtocol.SIZE_BATCH, layout.count - from))
    }

    private fun sharpen(first: Int, last: Int): PdfJob? {
        val zoom = view.zoom
        for (page in first..last) {
            val base = store.bases.get(page) ?: continue
            val points = store.points[page]
            if (points <= 0 || page in store.broken) continue
            if (layout.width * zoom <= base.width * SHARP_ENOUGH) {
                store.dropTile(page)
                continue
            }
            val part = RenderMaths.visiblePart(view.x, view.y, zoom, view.width, view.height,
                layout.top(page), layout.width, layout.pageHeight(page)) ?: continue
            val (left, top, width, height) = part
            val area = RectF(left / zoom, top / zoom, (left + width) / zoom, (top + height) / zoom)
            val had = store.tiles.get(page)
            if (had != null && had.zoom == zoom && covers(had.area, area)) continue
            return PdfJob.Tile(PdfSpec(page, width, height, layout.width * zoom / points,
                left.toFloat(), top.toFloat()), area, zoom)
        }
        return null
    }

    /** To within a pixel. */
    private fun covers(had: RectF, want: RectF) =
        (had.contains(want)) || abs(had.left - want.left) < 1 && abs(had.top - want.top) < 1 &&
            abs(had.right - want.right) < 1 && abs(had.bottom - want.bottom) < 1
}
