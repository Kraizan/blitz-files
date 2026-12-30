package app.blitzfiles.view

/** A tile's side in the pixels decoded. */
const val TILE_SIDE = 512

/**
 * A square of a photo, decoded at one in [sample] pixels: the one at [column] and [row] of the
 * grid for that sample.
 */
data class Tile(val sample: Int, val column: Int, val row: Int) {
    /** Its side in the photo's pixels, before the photo's edge cuts it. */
    val span get() = TILE_SIDE * sample
    val left get() = column * span
    val top get() = row * span
}

/**
 * The coarsest sample that still has a pixel for every one of the screen's, where the photo's
 * [imageWidth] pixels are drawn [shownWidth] wide.
 */
fun sampleFor(imageWidth: Int, shownWidth: Float): Int {
    var sample = 1
    while (sample * 2 <= imageWidth / shownWidth) sample *= 2
    return sample
}

/**
 * Writes into [into] the tiles that show in a view [viewWidth] by [viewHeight] where the photo
 * is drawn at [box], nearest the view's middle first, at most [most].
 */
fun visibleTiles(
    imageWidth: Int, imageHeight: Int, box: Box, viewWidth: Float, viewHeight: Float, most: Int,
    into: MutableList<Tile>,
) {
    into.clear()
    val scale = box.width / imageWidth
    if (scale <= 0f) return
    val sample = sampleFor(imageWidth, box.width)
    val span = TILE_SIDE * sample
    // What of the photo shows, in its own pixels.
    val left = maxOf(0f, -box.left / scale)
    val top = maxOf(0f, -box.top / scale)
    val right = minOf(imageWidth.toFloat(), (viewWidth - box.left) / scale)
    val bottom = minOf(imageHeight.toFloat(), (viewHeight - box.top) / scale)
    if (right <= left || bottom <= top) return
    for (row in (top / span).toInt()..((bottom - 1) / span).toInt()) {
        for (column in (left / span).toInt()..((right - 1) / span).toInt()) {
            into.add(Tile(sample, column, row))
        }
    }
    val midX = (viewWidth / 2 - box.left) / scale
    val midY = (viewHeight / 2 - box.top) / scale
    into.sortBy {
        val x = it.left + span / 2 - midX
        val y = it.top + span / 2 - midY
        x * x + y * y
    }
    while (into.size > most) into.removeAt(into.lastIndex)
}
