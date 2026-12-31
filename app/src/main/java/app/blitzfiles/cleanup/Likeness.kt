package app.blitzfiles.cleanup

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/*
 * Whether two photos look almost the same. A wrong yes can cost a photo, so every limit here
 * leans towards no. The limits come from SimilarTest, which makes the pictures they are tried on.
 */

/** How far apart the two proportions may be, as the logarithm of their ratio. */
internal const val SHAPE = 0.046f
internal const val SHAPE_STRICT = 0.012f
/** The mean difference of colour, and of brightness, between cells of the colour pictures. */
internal const val TINT = 7f
internal const val TINT_STRICT = 4f
internal const val LIGHT = 26f
internal const val LIGHT_STRICT = 8f
/** The most the colour of one cell may differ, the few worst aside: another coat, another thing. */
internal const val TINT_CELL = 13f
/** The mean difference of the grey pictures, in their own spread, and that of the worst part. */
internal const val DIFFERENCE = 0.16f
internal const val DIFFERENCE_PART = 0.62f
internal const val DIFFERENCE_STRICT = 0.14f
internal const val DIFFERENCE_PART_STRICT = 0.45f
/**
 * For text, screenshots and paper: the most any one small block of grey may differ on average,
 * at [DETAIL]. SimilarTest has resent copies under 28 and one changed figure over 50.
 */
internal const val BLOCK_DIFFERENCE = 36f
private const val BLOCK = 12
/** So many of the colour cells that differ most are passed over: an edge that moved. */
private const val CELLS_ASIDE = 2

/** The parts a picture is judged in, so that a small difference isn't lost in the mean. */
private const val PARTS = 8
/** How much one picture may be larger in the other, and moved, in cells: a crop or a burst. */
private val SCALES = floatArrayOf(1f, 0.975f, 1.026f, 0.95f, 1.053f)
private const val MOVES = 3
/** Every so many cells are looked at while the best place is searched for. */
private const val SAMPLED = 3
/** The spread of grey is taken to be at least this, so that noise isn't blown up. */
private const val LEAST_SPREAD = 10f

/** A picture's grey at most [DETAIL] pixels on its long side, its shape kept. */
class Detail(val wide: Int, val high: Int, val grey: ByteArray) {
    companion object {
        /** From a picture decoded to [wide] by [high], as ARGB. */
        fun of(pixels: IntArray, wide: Int, high: Int): Detail {
            val luma = FloatArray(wide * high) {
                val argb = pixels[it]
                val alpha = (argb ushr 24) / 255f
                (0.299f * (argb shr 16 and 255) + 0.587f * (argb shr 8 and 255) +
                    0.114f * (argb and 255)) * alpha + 255 * (1 - alpha)
            }
            val scale = minOf(1f, DETAIL.toFloat() / max(wide, high))
            val toWide = max(1, (wide * scale + 0.5f).toInt())
            val toHigh = max(1, (high * scale + 0.5f).toInt())
            val small = Print.shrink(luma, wide, high, toWide, toHigh)
            return Detail(toWide, toHigh, ByteArray(small.size) { (small[it] + 0.5f).toInt().toByte() })
        }
    }
}

/** How two grey pictures differ at their best fit: on the whole, and in the worst part. */
class Difference(val mean: Float, val part: Float)

object Likeness {
    /** Whether they look the same; for [Print.strict] ones, [sameText] has the last word. */
    fun same(a: Print, b: Print): Boolean {
        if (a.featureless || b.featureless) return false
        val strict = a.strict || b.strict
        val shape = shape(a) - shape(b)
        if (abs(shape) > if (strict) SHAPE_STRICT else SHAPE) return false
        val (tint, light) = colour(a, b)
        if (tint > (if (strict) TINT_STRICT else TINT)) return false
        if (light > (if (strict) LIGHT_STRICT else LIGHT)) return false
        if (worstTint(a, b) > TINT_CELL) return false
        val found = difference(a.grey, b.grey, if (strict) 0f else shape)
        return found.mean <= (if (strict) DIFFERENCE_STRICT else DIFFERENCE) &&
            found.part <= (if (strict) DIFFERENCE_PART_STRICT else DIFFERENCE_PART)
    }

    /** Text and paper, cell for cell: neither may have something that the other hasn't. */
    fun sameText(a: Detail, b: Detail): Boolean = blockDifference(a, b) <= BLOCK_DIFFERENCE

    /** The worst block's mean difference, with both brought to the smaller one's size. */
    fun blockDifference(a: Detail, b: Detail): Float {
        val (small, large) = if (a.wide.toLong() * a.high <= b.wide.toLong() * b.high) a to b else b to a
        val wide = small.wide
        val high = small.high
        if (wide < BLOCK || high < BLOCK) return Float.MAX_VALUE
        fun floats(d: Detail) = FloatArray(d.wide * d.high) { at(d.grey, it).toFloat() }
        val x = floats(small)
        val y = Print.shrink(floats(large), large.wide, large.high, wide, high)
        // A change of light over the whole counts for nothing.
        val shift = (x.sum() - y.sum()) / x.size
        var worst = 0f
        var top = 0
        while (top < high) {
            val row = minOf(top, high - BLOCK)
            var left = 0
            while (left < wide) {
                val column = minOf(left, wide - BLOCK)
                var sum = 0f
                for (i in row until row + BLOCK) for (j in column until column + BLOCK) {
                    sum += abs(x[i * wide + j] - y[i * wide + j] - shift)
                }
                worst = max(worst, sum / (BLOCK * BLOCK))
                left += BLOCK / 2
            }
            top += BLOCK / 2
        }
        return worst
    }

    /** The colour difference of the cell that differs most, a few aside. */
    fun worstTint(a: Print, b: Print): Float {
        val cells = FloatArray(COLOUR * COLOUR) {
            (abs(at(a.colour, it * 3 + 1) - at(b.colour, it * 3 + 1)) +
                abs(at(a.colour, it * 3 + 2) - at(b.colour, it * 3 + 2))) / 2f
        }
        cells.sort()
        return cells[cells.size - 1 - CELLS_ASIDE]
    }

    private fun shape(p: Print) = ln(p.width.toFloat() / p.height)

    /** The mean difference in colour, and in brightness. */
    fun colour(a: Print, b: Print): Pair<Float, Float> {
        var tint = 0
        var light = 0
        for (i in 0 until COLOUR * COLOUR) {
            light += at(b.colour, i * 3) - at(a.colour, i * 3)
            tint += abs(at(a.colour, i * 3 + 1) - at(b.colour, i * 3 + 1)) +
                abs(at(a.colour, i * 3 + 2) - at(b.colour, i * 3 + 2))
        }
        val cells = (COLOUR * COLOUR).toFloat()
        return tint / (cells * 2) to abs(light / cells)
    }

    private fun at(bytes: ByteArray, i: Int) = bytes[i].toInt() and 255

    /**
     * The grey pictures, [b] moved and scaled a little to where it fits [a] best. [shape] is how
     * much wider in proportion [a] is, which a crop from one side makes.
     */
    fun difference(a: ByteArray, b: ByteArray, shape: Float = 0f): Difference {
        val stretch = exp(shape / 2)
        val first = FloatArray(a.size) { at(a, it).toFloat() }
        val second = FloatArray(b.size) { at(b, it).toFloat() }
        val x = FloatArray(a.size)
        val y = FloatArray(a.size)
        val part = IntArray(a.size)
        var best = Float.MAX_VALUE
        var bestScale = 1f
        var bestDx = 0
        var bestDy = 0
        for (scale in SCALES) for (dy in -MOVES..MOVES) for (dx in -MOVES..MOVES) {
            val n = pair(first, second, scale * stretch, scale / stretch, dx.toFloat(), dy.toFloat(), SAMPLED,
                x, y, null)
            val found = mean(x, y, n)
            if (found < best) {
                best = found
                bestScale = scale
                bestDx = dx
                bestDy = dy
            }
        }
        // Half a cell each way from there, which a whole one is too coarse for.
        var result = Difference(Float.MAX_VALUE, Float.MAX_VALUE)
        for (dy in -1..1) for (dx in -1..1) {
            val n = pair(first, second, bestScale * stretch, bestScale / stretch, bestDx + dx / 2f,
                bestDy + dy / 2f, 1, x, y, part)
            val found = judge(x, y, part, n)
            if (found.mean < result.mean) result = found
        }
        return result
    }

    /**
     * Puts into [x] and [y] the cells of [a] and what lies at them in [b], scaled about the
     * middle and moved, where both have something. Returns how many.
     */
    private fun pair(
        a: FloatArray, b: FloatArray, scaleX: Float, scaleY: Float, dx: Float, dy: Float,
        step: Int, x: FloatArray, y: FloatArray, part: IntArray?,
    ): Int {
        val side = GREY
        var n = 0
        val middle = (side - 1) / 2f
        var row = 0
        while (row < side) {
            val fy = (row - middle) * scaleY + middle + dy
            if (fy >= 0 && fy <= side - 1) {
                var column = 0
                while (column < side) {
                    val fx = (column - middle) * scaleX + middle + dx
                    if (fx >= 0 && fx <= side - 1) {
                        val left = floor(fx).toInt()
                        val top = floor(fy).toInt()
                        val right = if (left + 1 < side) left + 1 else left
                        val below = if (top + 1 < side) top + 1 else top
                        val u = fx - left
                        val v = fy - top
                        x[n] = a[row * side + column]
                        y[n] = (b[top * side + left] * (1 - u) + b[top * side + right] * u) * (1 - v) +
                            (b[below * side + left] * (1 - u) + b[below * side + right] * u) * v
                        if (part != null) {
                            part[n] = row * PARTS / side * PARTS + column * PARTS / side
                        }
                        n++
                    }
                    column += step
                }
            }
            row += step
        }
        return n
    }

    /** Takes each side's mean and spread out, so that a change of light counts for nothing. */
    private fun level(x: FloatArray, y: FloatArray, n: Int): FloatArray {
        var mx = 0f
        var my = 0f
        for (i in 0 until n) {
            mx += x[i]
            my += y[i]
        }
        mx /= n
        my /= n
        var sx = 0f
        var sy = 0f
        for (i in 0 until n) {
            sx += (x[i] - mx) * (x[i] - mx)
            sy += (y[i] - my) * (y[i] - my)
        }
        return floatArrayOf(mx, my, max(LEAST_SPREAD, sqrt(sx / n)), max(LEAST_SPREAD, sqrt(sy / n)))
    }

    private fun mean(x: FloatArray, y: FloatArray, n: Int): Float {
        if (n == 0) return Float.MAX_VALUE
        val (mx, my, sx, sy) = level(x, y, n)
        var sum = 0f
        for (i in 0 until n) sum += abs((x[i] - mx) / sx - (y[i] - my) / sy)
        return sum / n
    }

    private fun judge(x: FloatArray, y: FloatArray, part: IntArray, n: Int): Difference {
        if (n == 0) return Difference(Float.MAX_VALUE, Float.MAX_VALUE)
        val (mx, my, sx, sy) = level(x, y, n)
        val sums = FloatArray(PARTS * PARTS)
        val counts = IntArray(PARTS * PARTS)
        var all = 0f
        for (i in 0 until n) {
            val d = abs((x[i] - mx) / sx - (y[i] - my) / sy)
            all += d
            sums[part[i]] += d
            counts[part[i]]++
        }
        var worst = 0f
        for (i in sums.indices) if (counts[i] > 0) worst = max(worst, sums[i] / counts[i])
        return Difference(all / n, worst)
    }
}

private operator fun FloatArray.component1() = this[0]
private operator fun FloatArray.component2() = this[1]
private operator fun FloatArray.component3() = this[2]
private operator fun FloatArray.component4() = this[3]
