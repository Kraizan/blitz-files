package app.blitzfiles.home

import app.blitzfiles.design.Style
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The least middle width of each type's area, in the map's unit, that holds its name and size
 * clear of the slants: sets to try in turn, the larger text first.
 */
class NameWidths(
    /** For a high row, and for the others. */
    val tall: List<FloatArray>, val low: List<FloatArray>,
    /** The height from which a row is high: it takes [tall], and its two lines the large figure. */
    val tallRow: Float,

    /** The least height of a row whose name and size have their room over and under them. */
    val rowLeast: Float,
    /** And without that room, for a map too low to give it. */
    val rowTight: Float,
    /** For a row from [brokenRow] high, which has room for a name over two lines. */
    val broken: List<FloatArray>,
    val brokenRow: Float,
)

/** What a map was last laid out as, so that small changes in the sizes move nothing. */
class MapMemory(val order: IntArray, val rows: IntArray) {
    override fun toString() = order.joinToString("") + "/" + rows.joinToString("")

    companion object {
        fun parse(text: String?): MapMemory? {
            val parts = text?.split('/') ?: return null
            if (parts.size != 2) return null
            val order = IntArray(parts[0].length) { parts[0][it] - '0' }
            val rows = IntArray(parts[1].length) { parts[1][it] - '0' }
            val whole = order.sorted() == (0 until StorageMap.TYPES).toList() &&
                rows.all { it > 0 } && rows.sum() == StorageMap.TYPES
            return if (whole) MapMemory(order, rows) else null
        }
    }
}

/**
 * The storage map's layout: a block of rows, each cut by slanted lines into areas. The
 * types run largest first, left to right and then down. All lengths are in one unit. Plain
 * arithmetic, so that it can be tested and run off the main thread.
 */
class StorageMap private constructor(
    val width: Float,
    val height: Float,
    /** For each type, its four corners as (x, y): top left, top right, bottom right, bottom left. */
    val cells: Array<FloatArray>,
    /** The types, largest first. */
    val order: IntArray,
    /** How many areas each row has, from the top. */
    val rows: IntArray,
) {
    val memory get() = MapMemory(order, rows)

    /** The type whose area holds (x, y), or -1: what is drawn there is what is touched. */
    fun hit(x: Float, y: Float): Int = cells.indices.firstOrNull { contains(cells[it], x, y) } ?: -1

    fun area(type: Int): Float {
        val p = cells[type]
        var twice = 0f
        for (i in 0 until p.size step 2) {
            val j = (i + 2) % p.size
            twice += p[i] * p[j + 1] - p[j] * p[i + 1]
        }
        return abs(twice) / 2
    }

    companion object {
        const val TYPES = 6
        /** How many numbers an area's outline takes: (x, y) at each of its four corners. */
        const val POINTS = 8

        /** Room for every area's outline. */
        fun blank() = Array(TYPES) { FloatArray(POINTS) }

        /**
         * Sets [line] to the middle of the gap on area [i]'s left and then on the one over it,
         * as (x0, y0, x1, y1), for a map [width] wide; [draw] is called for each it has. The
         * screen's edges have none.
         */
        inline fun gaps(cells: Array<FloatArray>, i: Int, width: Float, line: FloatArray,
            draw: (FloatArray) -> Unit) {
            val p = cells[i]
            if (p[0] > 0 || p[6] > 0) {
                line[0] = p[0]
                line[1] = p[1]
                line[2] = p[6]
                line[3] = p[7]
                draw(line)
            }
            if (p[1] > 0) {
                line[0] = 0f
                line[1] = p[1]
                line[2] = width
                line[3] = p[1]
                draw(line)
            }
        }

        /** Draws an outline: [move] to its first corner, then [line] to each of the others. */
        inline fun trace(points: FloatArray, move: (Float, Float) -> Unit,
            line: (Float, Float) -> Unit) {
            move(points[0], points[1])
            var at = 2
            while (at < points.size) {
                line(points[at], points[at + 1])
                at += 2
            }
        }
        /** A row without names to hold, which is as high as a finger needs. */
        private const val ROW = 48f
        private const val LEAST_WIDE = 66f
        private const val LEAST_TOUCHED = 48f
        private const val MOST_ROWS = 3
        private const val SHORTFALL = 4f
        /** A type keeps its place until another is this much larger. */
        private const val OVERTAKES = 1.05
        /**
         * What a layout is marked down, beside how far its areas are from the sizes. Two rows
         * with the higher on top are the look: one or three are for where two can't be.
         */
        private const val OUT_OF_ORDER = 20.0
        private const val OUT_OF_ORDER_FOR_WORDS = 0.1
        private const val SMALLER_WORDS = 1.5
        private const val NOT_TWO_ROWS = 40.0
        private const val HIGHER_BELOW = 1.0
        private const val KEPT = 0.04

        /** Every way to put the six into one, two or three rows, in order. */
        private val SPLITS: List<IntArray> = buildList {
            fun split(left: Int, done: IntArray) {
                if (left == 0) add(done)
                else if (done.size < MOST_ROWS) for (n in 1..left) split(left - n, done + n)
            }
            split(TYPES, IntArray(0))
        }

        fun contains(p: FloatArray, x: Float, y: Float): Boolean {
            var inside = false
            var j = p.size - 2
            for (i in 0 until p.size step 2) {
                if ((p[i + 1] > y) != (p[j + 1] > y) &&
                    x < (p[j] - p[i]) * (y - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) inside = !inside
                j = i
            }
            return inside
        }

        /**
         * [sizes] of the six types, laid out largest first. Each row's height follows what its
         * types take together and each area's width its own, neither under what its words need,
         * which the larger ones give up. Of the ways to fill the rows, the one whose areas are
         * nearest the sizes, with no smaller type the larger, is taken; [last] is kept while it
         * is about as good.
         */
        fun solve(
            sizes: LongArray, width: Float, height: Float,
            /** The least width of an area, where there are no [names]. */
            narrowest: Float = LEAST_WIDE,
            names: NameWidths? = null,
            last: MapMemory? = null,
        ): StorageMap {
            val order = orderOf(sizes, last)
            val size = DoubleArray(TYPES) { max(0L, sizes[order[it]]).toDouble() }
            val total = size.sum()
            val share = DoubleArray(TYPES) { if (total > 0) size[it] / total else 1.0 / TYPES }
            val least = if (names == null) ROW
                else if (height >= 2 * names.rowLeast) names.rowLeast else names.rowTight
            val tiers = if (names == null) 1 else max(names.tall.size, names.low.size)

            var best: StorageMap? = null
            var bestScore = Double.MAX_VALUE
            fun attempt(tier: Int, squeeze: Boolean) {
                for (split in SPLITS) {
                    // A low map, as beside the recent files, still takes two rows of a little less.
                    if (split.size > 1 && split.size * (least - SHORTFALL) > height) continue
                    val of = DoubleArray(split.size)
                    var at = 0
                    split.forEachIndexed { row, count -> repeat(count) { of[row] += share[at++] } }
                    val high = shared(of, height.toDouble(),
                        DoubleArray(split.size) { min(least, height / split.size).toDouble() })
                    val cells = blank()
                    // Which areas are only as wide as their words.
                    val held = BooleanArray(TYPES)
                    var from = 0
                    var top = 0f
                    var fits = true
                    for (row in split.indices) {
                        val count = split[row]
                        val tall = names != null && high[row] >= names.tallRow
                        val set = names?.let {
                            if (!tall) it.low else if (high[row] >= it.brokenRow) it.broken
                            else it.tall
                        }
                        val floor = DoubleArray(count) {
                            val own = set?.get(min(tier, set.lastIndex))?.get(order[from + it])
                                ?: min(narrowest, width / count)
                            max(own, LEAST_TOUCHED).toDouble()
                        }
                        // A larger type is no narrower than a smaller one, where there is room.
                        val level = floor.copyOf()
                        for (i in count - 2 downTo 0) level[i] = max(level[i], level[i + 1])
                        if (level.sum() <= width) level.copyInto(floor)
                        val sum = floor.sum()
                        if (sum > width) {
                            if (!squeeze) {
                                fits = false
                                break
                            }
                            for (i in floor.indices) floor[i] *= width / sum
                        }
                        val wide = shared(DoubleArray(count) { share[from + it] },
                            width.toDouble(), floor)
                        for (i in 0 until count) held[from + i] = wide[i] <= floor[i] + 0.01
                        val foot = if (row == split.lastIndex) height else top + high[row].toFloat()
                        row(cells, order, from, wide, top, foot, width)
                        top = foot
                        from += count
                    }
                    if (!fits) continue
                    val map = StorageMap(width, height, cells, order, split)
                    var score = score(map, size, share, held) + tier * SMALLER_WORDS
                    if (split.size != 2) score += NOT_TWO_ROWS
                    for (row in 1 until split.size) {
                        if (high[row] > high[row - 1] + 1) score += HIGHER_BELOW
                    }
                    if (last != null && split.contentEquals(last.rows)) score -= KEPT
                    if (score < bestScore) {
                        bestScore = score
                        best = map
                    }
                }
            }
            // Smaller words only where they put the areas in order or in two rows.
            for (tier in 0 until tiers) attempt(tier, squeeze = false)
            if (best == null) attempt(tiers - 1, squeeze = true)
            return best!!
        }

        /** Largest first; types that were in [last] swap only when one is clearly larger. */
        private fun orderOf(sizes: LongArray, last: MapMemory?): IntArray {
            if (last == null) {
                return (0 until TYPES).sortedByDescending { max(0L, sizes[it]) }.toIntArray()
            }
            val order = last.order.copyOf()
            for (i in 1 until TYPES) {
                var j = i
                while (j > 0 && sizes[order[j]] > max(0L, sizes[order[j - 1]]) * OVERTAKES) {
                    order[j] = order[j - 1].also { order[j - 1] = order[j] }
                    j--
                }
            }
            return order
        }

        /** How far [map] is from showing [size]. */
        private fun score(
            map: StorageMap, size: DoubleArray, share: DoubleArray, held: BooleanArray,
        ): Double {
            val whole = (map.width * map.height).toDouble()
            val part = DoubleArray(TYPES) { map.area(map.order[it]) / whole }
            var score = 0.0
            for (i in 0 until TYPES) score += abs(part[i] - share[i])
            for (a in 0 until TYPES) for (b in 0 until TYPES) {
                val more = part[b] - part[a]
                if (size[a] > size[b] && more * whole > 1) {
                    // What its words force is allowed, and costs by how much it misleads: a
                    // little more where the two are far apart in size.
                    score += if (held[b]) OUT_OF_ORDER_FOR_WORDS else OUT_OF_ORDER
                    score += more * 10 * (size[a] / max(size[b], 1.0)).coerceAtMost(4.0)
                } else if (a < b && size[a] == size[b]) {
                    score += abs(more)
                }
            }
            return score
        }

        /** Shares [whole] by [size], none under its [least]. */
        private fun shared(size: DoubleArray, whole: Double, least: DoubleArray): DoubleArray {
            val out = DoubleArray(size.size)
            fun fill(scale: Double): Double {
                for (i in size.indices) out[i] = max(least[i], scale * size[i])
                return out.sum()
            }
            var low = 0.0
            val some = size.filter { it > 0 }.minOrNull()
            if (some != null) {
                var high = whole / some
                // Enough to place a cut to far under a pixel, however unlike the sizes.
                repeat(80) {
                    val mid = (low + high) / 2
                    if (fill(mid) > whole) high = mid else low = mid
                }
            }
            fill(low)
            // What scaling can't place, as when all are zero, goes to all alike.
            val rest = (whole - out.sum()) / size.size
            for (i in out.indices) out[i] += rest
            return out
        }

        private fun row(
            cells: Array<FloatArray>, order: IntArray, from: Int, widths: DoubleArray,
            top: Float, bottom: Float, width: Float,
        ) {
            val lean = (bottom - top) * Style.TAN / 2
            var x = 0f
            widths.forEachIndexed { at, wide ->
                val first = at == 0
                val last = at == widths.lastIndex
                val next = if (last) width else x + wide.toFloat()
                floatArrayOf(
                    if (first) 0f else x + lean, top, if (last) width else next + lean, top,
                    if (last) width else next - lean, bottom, if (first) 0f else x - lean, bottom,
                ).copyInto(cells[order[from + at]])
                x = next
            }
        }
    }
}
