package app.blitzfiles.view

/** A rectangle in pixels. Nothing here needs Android. */
data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

/** How much more than fitted a zoom has to be to be worth a double tap. */
private const val WORTH_IT = 1.2f
/** What a double tap does to a photo that is small enough to show nearly whole at 1:1. */
private const val SMALL_PHOTO_ZOOM = 2f
/** The most a pinch zooms: this far past 1:1, and never less than this past fitted. */
private const val PAST_ONE_TO_ONE = 2f
private const val LEAST_MOST = 4f

/**
 * How a photo of [imageWidth] by [imageHeight] sits in a view. A zoom is relative to fitted, 1,
 * and a shift is how far the photo's middle is from the view's.
 */
class Camera(
    val viewWidth: Float, val viewHeight: Float, val imageWidth: Float, val imageHeight: Float,
) {
    /** Screen pixels for one of the photo's, fitted: all of it, as large as it goes. */
    val fit = minOf(viewWidth / imageWidth, viewHeight / imageHeight)
    /** The zoom at which it covers the view. */
    val fill = maxOf(viewWidth / imageWidth, viewHeight / imageHeight) / fit
    /** The zoom at which one of its pixels is one of the screen's. */
    val oneToOne = 1f / fit
    val most = maxOf(oneToOne * PAST_ONE_TO_ONE, fill * PAST_ONE_TO_ONE, LEAST_MOST)

    /** Where a double tap on a fitted photo goes: 1:1, or else filling the view. */
    val doubleTapZoom = when {
        oneToOne > WORTH_IT -> oneToOne
        fill > WORTH_IT -> fill
        else -> SMALL_PHOTO_ZOOM
    }

    fun width(zoom: Float) = imageWidth * fit * zoom
    fun height(zoom: Float) = imageHeight * fit * zoom

    /** The furthest the photo can be shifted either way without showing ground past its edge. */
    fun mostX(zoom: Float) = maxOf(0f, (width(zoom) - viewWidth) / 2)
    fun mostY(zoom: Float) = maxOf(0f, (height(zoom) - viewHeight) / 2)

    fun clampX(x: Float, zoom: Float) = x.coerceIn(-mostX(zoom), mostX(zoom))
    fun clampY(y: Float, zoom: Float) = y.coerceIn(-mostY(zoom), mostY(zoom))

    /**
     * The shift that keeps what is under [focus] there as the zoom goes from [from] to [to].
     * One axis; [middle] is the view's.
     */
    fun shiftAbout(focus: Float, middle: Float, shift: Float, from: Float, to: Float): Float {
        val centre = middle + shift
        return focus - middle - (focus - centre) * to / from
    }

    /** Where the photo is drawn. */
    fun box(zoom: Float, x: Float, y: Float): Box {
        val wide = width(zoom)
        val high = height(zoom)
        return Box((viewWidth - wide) / 2 + x, (viewHeight - high) / 2 + y, wide, high)
    }
}

/**
 * The part of [box], a photo [ratio] wide to 1 high, that a picture cropped from its middle
 * shows, when the picture is [cropRatio] wide to 1 high.
 */
fun cropWithin(box: Box, ratio: Float, cropRatio: Float): Box {
    var wide = box.width
    var high = box.height
    if (cropRatio < ratio) wide = box.height * cropRatio else high = box.width / cropRatio
    return Box(box.left + (box.width - wide) / 2, box.top + (box.height - high) / 2, wide, high)
}

/** A photo [ratio] wide to 1 high, filling [cell] as a thumbnail does: what runs past is cut. */
fun coverOf(cell: Box, ratio: Float): Box {
    val wide = maxOf(cell.width, cell.height * ratio)
    val high = wide / ratio
    return Box(cell.left + (cell.width - wide) / 2, cell.top + (cell.height - high) / 2, wide, high)
}

fun between(a: Box, b: Box, part: Float) = Box(
    a.left + (b.left - a.left) * part, a.top + (b.top - a.top) * part,
    a.width + (b.width - a.width) * part, a.height + (b.height - a.height) * part)
