package app.blitzfiles.cleanup

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import app.blitzfiles.core.textOf
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Text and paper compared at once keep this many details, about a megabyte each. */
private const val DETAILS_KEPT = 8
private const val COMPARE_CHUNK = 64 * 1024

/** [Sight] as Android decodes. One thread for [detail] at a time. */
class Decoding : Sight {
    private val details = object : LinkedHashMap<Int, Detail>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Detail>?) =
            size > DETAILS_KEPT
    }

    override fun look(item: Item): Sight.Looked? {
        val file = fileOf(item.path) ?: return null
        val print = try {
            decode(file, DECODE_SIDE) { pixels, wide, high, width, height ->
                val screenshot = file.path.contains("screenshot", ignoreCase = true)
                Print.of(pixels, wide, high, width, height, screenshot)
            }
        } catch (e: ImageDecoder.DecodeException) {
            null
        } catch (e: IOException) {
            return null
        } catch (e: RuntimeException) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        }
        // Written to meanwhile: what was read is of no file that the list has.
        if (file.length() != item.size || file.lastModified() / 1000 != item.time) return null
        return Sight.Looked(print)
    }

    /** A name that isn't valid UTF-8 has no File. */
    private fun fileOf(path: ByteArray): File? {
        return textOf(path)?.let(::File)
    }

    /**
     * Decodes [file] small, upright and in sRGB. The thumbnail in its EXIF data is not used:
     * editors may leave an old one there. Null for one that is animated or tiny.
     */
    private fun <T> decode(
        file: File, least: Int, use: (IntArray, Int, Int, Int, Int) -> T,
    ): T? {
        var width = 0
        var height = 0
        var skip = false
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            width = info.size.width
            height = info.size.height
            skip = info.isAnimated || minOf(width, height) < LEAST_SIDE
            decoder.setTargetSampleSize(
                if (skip) maxOf(1, maxOf(width, height)) else sampleFor(width, height, least))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        try {
            if (skip) return null
            // The size as it is seen, whichever way it was stored.
            if ((bitmap.width > bitmap.height) != (width > height) && bitmap.width != bitmap.height) {
                width = height.also { height = width }
            }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return use(pixels, bitmap.width, bitmap.height, width, height)
        } finally {
            bitmap.recycle()
        }
    }

    override fun detail(photo: Photo): Detail? = details[photo.id] ?: try {
        fileOf(photo.path)?.let { file ->
            decode(file, DETAIL) { pixels, wide, high, _, _ -> Detail.of(pixels, wide, high) }
        }?.also { details[photo.id] = it }
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    override fun identical(a: Photo, b: Photo, stopped: () -> Boolean): Boolean? {
        val first = fileOf(a.path) ?: return false
        val second = fileOf(b.path) ?: return false
        return try {
            first.inputStream().use { one ->
                second.inputStream().use { two ->
                    val x = ByteArray(COMPARE_CHUNK)
                    val y = ByteArray(COMPARE_CHUNK)
                    while (true) {
                        if (stopped()) return null
                        val n = fill(one, x)
                        if (n != fill(two, y) || !java.util.Arrays.equals(x, 0, n, y, 0, n)) {
                            return false
                        }
                        if (n < x.size) break
                    }
                    true
                }
            }
        } catch (e: IOException) {
            null
        }
    }

    /** Reads until [into] is full or [from] has ended; how much it took. */
    private fun fill(from: InputStream, into: ByteArray): Int {
        var n = 0
        while (n < into.size) {
            val read = from.read(into, n, into.size - n)
            if (read < 0) break
            n += read
        }
        return n
    }
}
