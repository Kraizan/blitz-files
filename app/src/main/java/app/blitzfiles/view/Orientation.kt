package app.blitzfiles.view

/**
 * The eight ways a photo's stored pixels can be turned and mirrored to be seen, numbered as
 * EXIF numbers them. ImageDecoder applies it and BitmapRegionDecoder doesn't, so tiles are
 * asked for in stored coordinates and drawn turned. Nothing here needs Android.
 */
class Orientation(
    exif: Int,
    /** The photo's size as stored. */
    private val rawWidth: Int, private val rawHeight: Int,
) {
    private val way = if (exif in 1..8) exif else 1

    /** Whether width and height change places. */
    val swaps = way >= 5

    val width = if (swaps) rawHeight else rawWidth
    val height = if (swaps) rawWidth else rawHeight

    /**
     * The matrix from stored to seen coordinates, as android.graphics.Matrix takes it: scale x,
     * skew x, move x, skew y, scale y, move y.
     */
    fun matrix(): FloatArray {
        val w = rawWidth.toFloat()
        val h = rawHeight.toFloat()
        return when (way) {
            2 -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)
            3 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)
            4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)
            5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)
            6 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)
            7 -> floatArrayOf(0f, -1f, h, -1f, 0f, w)
            8 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)
            else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        }
    }

    /**
     * Writes into [raw] where the seen rectangle [left], [top], [right], [bottom] is stored, as
     * left, top, right, bottom.
     */
    fun toRaw(left: Int, top: Int, right: Int, bottom: Int, raw: IntArray) {
        val x1: Int
        val y1: Int
        val x2: Int
        val y2: Int
        when (way) {
            2 -> { x1 = rawWidth - right; y1 = top; x2 = rawWidth - left; y2 = bottom }
            3 -> { x1 = rawWidth - right; y1 = rawHeight - bottom
                x2 = rawWidth - left; y2 = rawHeight - top }
            4 -> { x1 = left; y1 = rawHeight - bottom; x2 = right; y2 = rawHeight - top }
            5 -> { x1 = top; y1 = left; x2 = bottom; y2 = right }
            6 -> { x1 = top; y1 = rawHeight - right; x2 = bottom; y2 = rawHeight - left }
            7 -> { x1 = rawWidth - bottom; y1 = rawHeight - right
                x2 = rawWidth - top; y2 = rawHeight - left }
            8 -> { x1 = rawWidth - bottom; y1 = left; x2 = rawWidth - top; y2 = right }
            else -> { x1 = left; y1 = top; x2 = right; y2 = bottom }
        }
        raw[0] = x1
        raw[1] = y1
        raw[2] = x2
        raw[3] = y2
    }
}
