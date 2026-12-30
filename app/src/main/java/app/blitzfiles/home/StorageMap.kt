package app.blitzfiles.home

import app.blitzfiles.design.Style
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * How wide an area must be for each type's name, in the map's unit: sets to try in turn, the
 * larger text first. [tall] is for a high row, [low] for the others.
 */
class NameWidths(
    val tall: List<FloatArray>, val low: List<FloatArray>,
    /** For name and size on one line, which a thin row tries first. */
    val lines: List<FloatArray>,
    /** The height from which a row is high: it takes [tall], and its two lines the large figure. */
    val tallRow: Float,
)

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
) {
    private fun inOrder(sizes: LongArray) = (0 until TYPES).all { a ->
        (0 until TYPES).all { b -> sizes[a] <= sizes[b] || area(a) >= area(b) - 1f }
    }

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
        /** Two rows need this much height; under it there is one. */
        private const val TWO_ROWS = 96f
        private const val ROW = 48f
        private const val TALL_MAP = 140f
        private const val GENTLE = 0.11
        private const val LEAST_WIDE = 66f
        private const val LEAST_TOUCHED = 48f
        /** Each of the two rows that a row of names too wide becomes. */
        private const val LOW_ROW = 34f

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
         * [sizes] of the six types. Areas follow size and are never in the other order; one too
         * small to be to scale has the least that can still be seen and touched. With [names],
         * that least is what the area's name takes, and a row whose names don't fit is two rows.
         */
        fun solve(
            sizes: LongArray, width: Float, height: Float,
            /** The least width of an area, where the row has room for that and no [names]. */
            narrowest: Float = LEAST_WIDE,
            /** What large text adds to the lower row. */
            grow: Float = 0f,
            names: NameWidths? = null,
        ): StorageMap {
            val order = (0 until TYPES).sortedByDescending { max(0L, sizes[it]) }.toIntArray()
            val size = DoubleArray(TYPES) { max(0L, sizes[order[it]]).toDouble() }

            fun made(names: NameWidths?, wrap: Boolean = true): StorageMap {
                val rows = rowsFor(size, order, width, height, narrowest, grow, names, wrap)
                // Room for whole lines is given only where it needn't squeeze the row above.
                val cells = lay(rows, size, order, width, height, narrowest, names, lines = true)
                    ?: lay(rows, size, order, width, height, narrowest, names, lines = false)!!
                return StorageMap(width, height, cells, order)
            }
            // A row of one area alone, or of long names, can outgrow those above it. The
            // names then give way, step by step: the larger must have the larger area.
            return made(names).takeIf { it.inOrder(sizes) }
                ?: made(names, wrap = false).takeIf { it.inOrder(sizes) }
                ?: made(null)
        }

        /**
         * The least width of each of [count] areas from [from]: its name's, and no less than
         * that of a smaller one's after it. The first of the sets of names that fits the row,
         * or else the last.
         */
        private fun needs(
            from: Int, count: Int, tall: Boolean,
            order: IntArray, width: Float, narrowest: Float, names: NameWidths?,
            lines: Boolean = true,
        ): DoubleArray {
            val sets = names?.let { if (tall) it.tall else if (lines) it.lines + it.low else it.low } ?: return DoubleArray(count) {
                min(narrowest, width / count).toDouble()
            }
            var out = DoubleArray(count)
            for (set in sets) {
                out = DoubleArray(count) { max(set[order[from + it]], LEAST_TOUCHED).toDouble() }
                for (i in count - 2 downTo 0) out[i] = max(out[i], out[i + 1])
                if (out.sum() <= width) break
            }
            return out
        }

        /** Each row's first type, how many it has, and its height. */
        private fun rowsFor(
            size: DoubleArray, order: IntArray, width: Float, height: Float,
            narrowest: Float, grow: Float, names: NameWidths?, wrap: Boolean,
        ): List<Row> {
            // One type that dwarfs the rest has the upper row to itself.
            val first = if (height < TWO_ROWS) TYPES else if (size[1] * 8 < size[0]) 1 else 3
            val upper = if (first == TYPES) height else {
                // The drawing's rows: 92 over 49, and 61 over 48 where the map is shorter.
                val lower = (if (height >= TALL_MAP) 50.5f else 49.5f) + grow
                (height - lower).coerceIn(ROW, height - ROW)
            }
            val rows = ArrayList<Row>(3)
            val rest = if (first == TYPES) 0 else first
            val below = TYPES - rest
            val wraps = wrap && names != null && needs(rest, below, names.tallRow <= upper && rest == 0, order, width, narrowest, names)
                .sum() > width
            if (first < TYPES) rows.add(Row(0, first, upper))
            val lower = if (first == TYPES) height else height - upper
            if (!wraps) {
                rows.add(Row(rest, below, lower))
            } else {
                // The fewer and larger above, so that each is wider than any below.
                val some = below / 2
                var both = lower
                if (first < TYPES) {
                    both = max(lower, 2 * (LOW_ROW + grow)).coerceAtMost(height - LOW_ROW)
                    rows[0] = Row(0, first, height - both)
                }
                rows.add(Row(rest, some, both / 2))
                rows.add(Row(rest + some, below - some, both / 2))
            }
            return rows
        }

        /**
         * The outlines of the areas in [rows]. Null if, with room for whole [lines], a row
         * can't have the least widths it is to have.
         */
        private fun lay(
            rows: List<Row>, size: DoubleArray, order: IntArray, width: Float, height: Float,
            narrowest: Float, names: NameWidths?, lines: Boolean,
        ): Array<FloatArray>? {
            val least = rows.map {
                needs(it.from, it.count, names != null && it.high >= names.tallRow, order, width, narrowest, names, lines)
            }
            val cells = blank()
            var top = 0f
            var most = width.toDouble()
            rows.forEachIndexed { at, now ->
                val next = rows.getOrNull(at + 1)
                if (next != null) {
                    // A row's areas are kept wide enough that the one under it, which must fill
                    // its width with none larger than the smallest above, can still differ
                    // among itself, and have room for its names.
                    val share = min(width.toDouble() / now.count,
                        width.toDouble() / next.count * next.high / now.high * 1.25)
                    val under = least[at + 1][0] * next.high / now.high
                    for (i in least[at].indices) least[at][i] = maxOf(least[at][i], share, under)
                }
                val sum = least[at].sum()
                if (sum > width && lines && names != null) return null
                if (sum > width) for (i in least[at].indices) least[at][i] *= width / sum
                val shares = DoubleArray(now.count) {
                    val of = size[now.from + it]
                    // Under the first row widths follow size only gently, so that the small
                    // types keep room for their names; the larger is still the wider.
                    if (at == 0) of else if (of > 0) of.pow(GENTLE) else 0.0
                }
                val wide = widths(shares, width.toDouble(), least[at], most)
                val foot = if (next == null) height else top + now.high
                row(cells, order, now.from, wide, top, foot, width)
                if (next != null) most = wide.last() * now.high / next.high
                top = foot
            }
            return cells
        }

        private class Row(val from: Int, val count: Int, val high: Float)

        /**
         * Shares [whole] by [size], largest first, each between its [least], which never rises
         * along the row, and [most].
         */
        private fun widths(
            size: DoubleArray, whole: Double, least: DoubleArray, most: Double,
        ): DoubleArray {
            val out = DoubleArray(size.size)
            fun fill(scale: Double): Double {
                for (i in size.indices) {
                    out[i] = (scale * size[i]).coerceIn(least[i], max(least[i], most))
                }
                return out.sum()
            }
            var low = 0.0
            if (size[0] > 0) {
                var high = whole / (size.filter { it > 0 }.min())
                // Enough to place a cut to far under a pixel.
                repeat(40) {
                    val mid = (low + high) / 2
                    if (fill(mid) > whole) high = mid else low = mid
                }
            }
            fill(low)
            // What scaling can't place, as when all are zero, goes to those with room, alike.
            var rest = whole - out.sum()
            for (i in size.indices.reversed()) {
                val add = min(rest / (i + 1), max(least[i], most) - out[i])
                out[i] += add
                rest -= add
            }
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
