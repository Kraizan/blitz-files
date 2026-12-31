package app.blitzfiles.cleanup

import java.io.DataInput
import java.io.DataOutput
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The grey picture two ordinary photos are compared on, cells a side. */
internal const val GREY = 48
/**
 * The long side text and screenshots are compared at, cell for cell, when all else says they are
 * one: a single changed figure must show. Both are brought to the smaller one's size.
 */
internal const val DETAIL = 1024
/** The colour picture, cells a side. */
internal const val COLOUR = 8

/** The picture the hashes are made from, and how much of its spectrum the first one keeps. */
private const val HASHED = 32
private const val SPECTRUM = 8

/**
 * A picture whose grey varies less than this, once an even slope of light is taken out, has
 * nothing to tell it by: a plain sky, a wall.
 */
private const val LEAST_DETAIL = 8f
/** One darker than this on average is left alone, too. */
private const val LEAST_LIGHT = 40f
/** Cells this close to the commonest grey are its background. */
private const val BACKGROUND_SPREAD = 6
/**
 * A background over this much of the picture, with this many sharp steps beside it, means a page
 * or a screenshot; over [BARE_SHARE] of it, with or without.
 */
private const val BACKGROUND_SHARE = 0.42f
private const val BARE_SHARE = 0.75f
private const val SHARP_STEP = 32
private const val SHARP_SHARE = 0.02f
/** The picture those are counted on, cells a side. */
private const val TEXTURE = 128
/** As does this much of it being bright and without colour, as paper is. */
private const val PAPER_SHARE = 0.55f
private const val PAPER_LIGHT = 130
private const val PAPER_COLOUR = 14

/**
 * What a photo is told apart by, made from its pixels, turned upright. Needs no Android.
 * [width] and [height] are the whole picture's, not the decoded one's.
 */
class Print(
    val width: Int,
    val height: Int,
    /** Two hashes of the picture's layout, to find candidates by. Equality is never decided by them. */
    val hash: Long,
    val hash2: Long,
    /** Nothing to tell it by: it is like no other. */
    val featureless: Boolean,
    /** Text, a screenshot or paper, which is held to a stricter standard. */
    val strict: Boolean,
    val grey: ByteArray,
    /** Luma and two colour differences for each cell. */
    val colour: ByteArray,
    /** How crisp it is, to choose among shots of one resolution. See [Print.sharpness]. */
    val sharpness: Float = 0f,
) {
    fun write(out: DataOutput) {
        out.writeInt(width)
        out.writeInt(height)
        out.writeLong(hash)
        out.writeLong(hash2)
        out.writeByte((if (featureless) 1 else 0) or (if (strict) 2 else 0))
        out.write(grey)
        out.write(colour)
        out.writeFloat(sharpness)
    }

    companion object {
        fun read(from: DataInput): Print {
            val width = from.readInt()
            val height = from.readInt()
            val hash = from.readLong()
            val hash2 = from.readLong()
            val flags = from.readByte().toInt()
            val grey = ByteArray(GREY * GREY).also(from::readFully)
            val colour = ByteArray(COLOUR * COLOUR * 3).also(from::readFully)
            return Print(width, height, hash, hash2, flags and 1 != 0, flags and 2 != 0, grey, colour,
                from.readFloat())
        }

        /**
         * [pixels] is the picture decoded to [wide] by [high], as ARGB. [screenshot] is what its
         * name or folder says.
         */
        fun of(
            pixels: IntArray, wide: Int, high: Int, width: Int, height: Int, screenshot: Boolean,
        ): Print {
            val luma = FloatArray(wide * high)
            val blue = FloatArray(wide * high)
            val red = FloatArray(wide * high)
            for (i in 0 until wide * high) {
                val argb = pixels[i]
                // What is seen through stands on white.
                val alpha = (argb ushr 24) / 255f
                val under = 255f * (1 - alpha)
                val r = (argb shr 16 and 255) * alpha + under
                val g = (argb shr 8 and 255) * alpha + under
                val b = (argb and 255) * alpha + under
                val y = 0.299f * r + 0.587f * g + 0.114f * b
                luma[i] = y
                blue[i] = 128 + (b - y) * 0.564f
                red[i] = 128 + (r - y) * 0.713f
            }
            val grey = shrink(luma, wide, high, GREY, GREY)
            val small = shrink(luma, wide, high, HASHED, HASHED)
            val mean = small.average().toFloat()

            val colour = ByteArray(COLOUR * COLOUR * 3)
            listOf(luma, blue, red).forEachIndexed { channel, values ->
                shrink(values, wide, high, COLOUR, COLOUR).forEachIndexed { i, v ->
                    colour[i * 3 + channel] = byte(v)
                }
            }

            val texture = shrink(luma, wide, high, TEXTURE, TEXTURE)
            val background = backgroundShare(texture)
            val strict = screenshot || background >= BARE_SHARE ||
                background >= BACKGROUND_SHARE && sharpShare(texture) >= SHARP_SHARE ||
                paperShare(grey, shrink(blue, wide, high, GREY, GREY),
                    shrink(red, wide, high, GREY, GREY)) >= PAPER_SHARE

            return Print(width, height, spectrumHash(small),
                stepHash(shrink(luma, wide, high, SPECTRUM + 1, SPECTRUM)),
                unevenness(small) < LEAST_DETAIL || mean < LEAST_LIGHT, strict,
                ByteArray(grey.size) { byte(grey[it]) }, colour, sharpness(luma, wide, high))
        }

        /**
         * The variance of the Laplacian, over that of the grey so that a brighter or darker shot
         * of the same thing scores alike. Taken on the decoded pixels, as the smaller pictures
         * have lost the blur. It depends on the size decoded, so only photos of one size compare.
         */
        private fun sharpness(luma: FloatArray, wide: Int, high: Int): Float {
            var edges = 0.0
            var edgesSquared = 0.0
            var greys = 0.0
            var greysSquared = 0.0
            for (y in 1 until high - 1) {
                for (i in y * wide + 1 until y * wide + wide - 1) {
                    val here = luma[i]
                    val edge = luma[i - 1] + luma[i + 1] + luma[i - wide] + luma[i + wide] - 4 * here
                    edges += edge
                    edgesSquared += edge * edge
                    greys += here
                    greysSquared += here * here
                }
            }
            val count = (wide - 2) * (high - 2)
            val spread = greysSquared - greys * greys / count
            return if (spread > 0) ((edgesSquared - edges * edges / count) / spread).toFloat() else 0f
        }

        private fun sharpShare(cells: FloatArray): Float {
            var sharp = 0
            for (y in 0 until TEXTURE) for (x in 0 until TEXTURE - 1) {
                if (abs(cells[y * TEXTURE + x] - cells[y * TEXTURE + x + 1]) > SHARP_STEP) sharp++
            }
            return sharp.toFloat() / cells.size
        }

        /** How far the grey is, as a standard deviation, from the flat slope that fits it best. */
        private fun unevenness(small: FloatArray): Float {
            val middle = (HASHED - 1) / 2f
            var mean = 0f
            var across = 0f
            var down = 0f
            var room = 0f
            for (i in small.indices) mean += small[i]
            mean /= small.size
            for (i in small.indices) {
                val x = i % HASHED - middle
                across += x * (small[i] - mean)
                down += (i / HASHED - middle) * (small[i] - mean)
                room += x * x
            }
            var sum = 0f
            for (i in small.indices) {
                val off = small[i] - mean - across / room * (i % HASHED - middle) -
                    down / room * (i / HASHED - middle)
                sum += off * off
            }
            return sqrt(sum / small.size)
        }

        private fun byte(v: Float) = min(255, max(0, (v + 0.5f).toInt())).toByte()

        /** The mean over each of [toWide] by [toHigh] cells, parts of pixels counted as such. */
        internal fun shrink(
            from: FloatArray, wide: Int, high: Int, toWide: Int, toHigh: Int,
        ): FloatArray {
            val across = FloatArray(toWide * high)
            averageRuns(wide, toWide) { to, at, share ->
                for (y in 0 until high) across[y * toWide + to] += from[y * wide + at] * share
            }
            val out = FloatArray(toWide * toHigh)
            averageRuns(high, toHigh) { to, at, share ->
                for (x in 0 until toWide) out[to * toWide + x] += across[at * toWide + x] * share
            }
            return out
        }

        private inline fun averageRuns(from: Int, to: Int, add: (Int, Int, Float) -> Unit) {
            val step = from.toDouble() / to
            for (cell in 0 until to) {
                val start = cell * step
                val end = start + step
                var at = start.toInt()
                while (at < end - 1e-9 && at < from) {
                    val share = (min(end, at + 1.0) - max(start, at.toDouble())) / step
                    add(cell, at, share.toFloat())
                    at++
                }
            }
        }

        private fun backgroundShare(values: FloatArray): Float {
            val counts = IntArray(256)
            for (v in values) counts[min(255, max(0, v.toInt()))]++
            var run = 0
            var most = 0
            val window = BACKGROUND_SPREAD * 2 + 1
            for (i in 0 until 256) {
                run += counts[i]
                if (i >= window) run -= counts[i - window]
                most = max(most, run)
            }
            return most.toFloat() / values.size
        }

        private fun paperShare(luma: FloatArray, blue: FloatArray, red: FloatArray) =
            luma.indices.count {
                luma[it] >= PAPER_LIGHT && abs(blue[it] - 128) < PAPER_COLOUR &&
                    abs(red[it] - 128) < PAPER_COLOUR
            }.toFloat() / luma.size

        private val cosines = FloatArray(SPECTRUM * HASHED) {
            cos((2 * (it % HASHED) + 1) * (it / HASHED) * Math.PI / (2 * HASHED)).toFloat()
        }

        /** A bit for each of the lowest frequencies: whether it is above their median. */
        private fun spectrumHash(small: FloatArray): Long {
            val rows = FloatArray(HASHED * SPECTRUM)
            for (y in 0 until HASHED) for (u in 0 until SPECTRUM) {
                var sum = 0f
                for (x in 0 until HASHED) sum += small[y * HASHED + x] * cosines[u * HASHED + x]
                rows[y * SPECTRUM + u] = sum
            }
            val spectrum = FloatArray(SPECTRUM * SPECTRUM)
            for (v in 0 until SPECTRUM) for (u in 0 until SPECTRUM) {
                var sum = 0f
                for (y in 0 until HASHED) sum += rows[y * SPECTRUM + u] * cosines[v * HASHED + y]
                spectrum[v * SPECTRUM + u] = sum
            }
            // The first is only the brightness.
            val median = spectrum.copyOfRange(1, spectrum.size).also { it.sort() }[spectrum.size / 2 - 1]
            var hash = 0L
            for (i in 1 until spectrum.size) if (spectrum[i] > median) hash = hash or (1L shl i)
            return hash
        }

        /** A bit for each cell: whether it is darker than the one to its right. */
        private fun stepHash(cells: FloatArray): Long {
            var hash = 0L
            var bit = 0
            for (y in 0 until SPECTRUM) for (x in 0 until SPECTRUM) {
                val at = y * (SPECTRUM + 1) + x
                if (cells[at] < cells[at + 1]) hash = hash or (1L shl bit)
                bit++
            }
            return hash
        }
    }
}
