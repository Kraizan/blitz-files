package app.blitzfiles.view.pdf

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** Sizes and order of what gets drawn. Plain maths. */
object RenderMaths {
    /** No bitmap has more pixels than this many screens, nor a side longer than a texture's. */
    const val MOST_SCREENS = 2
    private const val LONGEST_SIDE = 8192

    /** A whole page as wide as the view, made smaller if it is very tall: width and height. */
    fun baseSize(viewWidth: Int, viewHeight: Int, shape: Float): IntArray {
        val most = viewWidth.toDouble() * viewHeight * MOST_SCREENS
        val tall = viewWidth.toDouble() * shape
        var scale = minOf(1.0, LONGEST_SIDE / tall, LONGEST_SIDE.toDouble() / viewWidth)
        if (viewWidth * tall * scale * scale > most) scale = sqrt(most / (viewWidth * tall))
        return intArrayOf(maxOf(1, (viewWidth * scale).toInt()), maxOf(1, (tall * scale).toInt()))
    }

    /**
     * The part of a page that is on screen, in screen pixels from the page's top left, as left,
     * top, width, height. Null if none of it is.
     */
    fun visiblePart(
        viewX: Double, viewY: Double, zoom: Float, viewWidth: Int, viewHeight: Int,
        pageTop: Double, pageWidth: Int, pageHeight: Double,
    ): IntArray? {
        val left = floor(viewX * zoom).toInt().coerceAtLeast(0)
        val top = floor((viewY - pageTop) * zoom).toInt().coerceAtLeast(0)
        val right = minOf(ceil(viewX * zoom).toInt() + viewWidth, (pageWidth * zoom).toInt())
        val end = minOf(ceil((viewY - pageTop) * zoom).toInt() + viewHeight,
            (pageHeight * zoom).toInt())
        if (right <= left || end <= top) return null
        return intArrayOf(left, top, right - left, end - top)
    }

    /**
     * The pages to have, most wanted first: those on screen, then [ahead] in the direction of
     * scrolling, then [behind] the other way, the nearest first.
     */
    fun order(
        first: Int, last: Int, count: Int, forward: Boolean, ahead: Int, behind: Int,
    ): IntArray {
        val out = ArrayList<Int>()
        val shown = first..last
        for (page in if (forward) shown else shown.reversed()) out.add(page)
        for (step in 1..ahead) out.add(if (forward) last + step else first - step)
        for (step in 1..behind) out.add(if (forward) first - step else last + step)
        return out.filter { it in 0 until count }.toIntArray()
    }
}
