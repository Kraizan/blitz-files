package app.blitzfiles.cleanup

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Process
import android.os.SystemClock
import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import app.blitzfiles.core.textOf
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** Photos decoded at once: more would take the phone from whoever is using it. */
private const val WORKERS = 2
/** Text and paper compared at once keep this many details, about a megabyte each. */
private const val DETAILS_KEPT = 8
/** Progress is told this often, and sets are made again no sooner than this. */
private const val TELL_MILLIS = 500L
private const val REGROUP_MILLIS = 3_000L
/** Making sets may take no more than one part in this of the time. */
private const val REGROUP_SHARE = 5
private const val COMPARE_CHUNK = 64 * 1024

/** Holds the scan's threads while the app is not on screen. */
class Gate {
    /** Held by the scan that has the fingerprint file open. */
    val file = Any()
    private var shut = false

    @Synchronized
    fun shut(on: Boolean) {
        shut = on
        if (!on) wake()
    }

    /** Also for a scan that is to stop. */
    @Synchronized
    fun wake() = (this as Object).notifyAll()

    @Synchronized
    fun pass(stopped: () -> Boolean) {
        while (shut && !stopped()) (this as Object).wait()
    }
}

/**
 * Looks at [photos] and puts those that are almost the same into sets, telling what it has as it
 * goes. Run on a thread of its own, which it holds until done or [stopped].
 */
class PhotoScan(
    private val cache: PrintCache,
    private val photos: List<Item>,
    private val gate: Gate,
    private val stopped: () -> Boolean,
    /** How many have been looked at. */
    private val progress: (Int) -> Unit,
    /** The sets so far, or null if they are as they were. */
    private val found: (List<Item>) -> Unit,
) {
    /** Each photo as it is compared, by its place in [photos]; null until looked at, or left out. */
    private val looked = arrayOfNulls<Pair<Photo, PrintCache.Entry>>(photos.size)
    private val details = object : LinkedHashMap<Int, Detail>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Detail>?) =
            size > DETAILS_KEPT
    }
    private val similar = Similar(
        { photo -> looked[photo.id]?.let { cache.print(it.second) } },
        ::detail,
        ::identical,
    )

    fun run() {
        val next = AtomicInteger()
        val done = AtomicInteger()
        val workers = List(WORKERS) {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                while (!stopped()) {
                    gate.pass(stopped)
                    val i = next.getAndIncrement()
                    if (i >= photos.size || stopped()) break
                    Turns.take(Priority.PHOTOS, hurry = stopped) { if (!stopped()) look(i) }
                    done.incrementAndGet()
                }
            }, "blitz-photos").apply { start() }
        }
        var grouped = SystemClock.elapsedRealtime()
        var cost = 0L
        var shown = emptyList<String>()
        var counted = 0
        fun regroup() {
            val start = SystemClock.elapsedRealtime()
            val all = synchronized(looked) { looked.mapNotNull { it?.first } }
            counted = all.size
            val sets = similar.sets(all) { gate.pass(stopped); stopped() } ?: return
            grouped = SystemClock.elapsedRealtime()
            cost = grouped - start
            val items = sets.flatMapIndexed { set, members ->
                members.map { Item(it.path, it.size, it.time, set) }
            }
            val shape = items.map { "${it.set} ${String(it.path, Charsets.ISO_8859_1)}" }
            if (shape == shown) return
            shown = shape
            if (!stopped()) found(items)
        }
        for (worker in workers) {
            while (worker.isAlive) {
                worker.join(TELL_MILLIS)
                if (stopped()) continue
                progress(done.get())
                val waited = SystemClock.elapsedRealtime() - grouped
                if (waited >= maxOf(REGROUP_MILLIS, cost * REGROUP_SHARE) &&
                    synchronized(looked) { looked.count { it != null } } > counted) regroup()
            }
        }
        if (stopped()) return
        progress(photos.size)
        regroup()
        if (!stopped()) cache.compact(photos.map { it.path })
    }

    private fun look(i: Int) {
        val item = photos[i]
        val entry = cache.entry(item.path, item.size, item.time) ?: read(item) ?: return
        val summary = entry.summary ?: return
        val photo = Photo(i, item.path, item.size, item.time, summary.width, summary.height,
            summary.hash, summary.hash2, summary.featureless)
        synchronized(looked) { looked[i] = photo to entry }
    }

    /** Decodes and notes [item]; null if that failed in a way that may pass. */
    private fun read(item: Item): PrintCache.Entry? {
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
        return cache.put(item.path, item.size, item.time, print)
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

    private fun detail(photo: Photo): Detail? = details[photo.id] ?: try {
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

    private fun identical(a: Photo, b: Photo): Boolean {
        val first = fileOf(a.path) ?: return false
        val second = fileOf(b.path) ?: return false
        return try {
            first.inputStream().use { one ->
                second.inputStream().use { two ->
                    val x = ByteArray(COMPARE_CHUNK)
                    val y = ByteArray(COMPARE_CHUNK)
                    while (true) {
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
            false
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
