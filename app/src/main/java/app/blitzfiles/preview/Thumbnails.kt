package app.blitzfiles.preview

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.os.CancellationSignal
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.annotation.ColorInt
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Work
import app.blitzfiles.view.Orientation
import app.blitzfiles.view.pdf.PdfPreviews
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/** Threads that decode ready previews, and that make pictures; how long an idle one lasts. */
private const val QUICK_THREADS = 2
/** A second slow thread where there are cores to spare: each may hold a large decode. */
private val SLOW_THREADS = if (Runtime.getRuntime().availableProcessors() >= 8) 2 else 1
/** The longest the slow lane waits for MediaStore's ids before decoding files itself. */
private const val IDS_WAIT_MS = 1000L
/** How far apart, as a part, an embedded thumbnail's shape and its picture's may be. */
private const val SHAPE_SLACK = 0.03f
private const val PDF_THREADS = 1
private const val PDF_LANE = 2
/** A page is asked for this much taller than its cell, so that a tall one is as wide as it. */
private const val PAGE_TALL = 2
private const val IDLE_SECONDS = 10L
/** How far below the default priority decoding runs. */
private const val PRIORITY_DROP = 4
/** The pictures kept in memory may take this part of what the app may use. */
private const val CACHE_SHARE = 8

/** Where a picture is made from. */
enum class ThumbSource {
    /** The preview MediaStore already keeps as a file. */
    READY,
    /** Asked of Android, which makes and keeps it. */
    ANDROID,
    /** Decoded from the file itself. */
    ORIGINAL,
    /** The small picture a camera puts inside its JPEG. */
    EMBEDDED,
}

/**
 * [id] is MediaStore's, or -1 if it has none. The times are when the ready preview and the file
 * were last changed, the preview's 0 if there is none.
 */
fun thumbSource(id: Long, readyModified: Long, fileModified: Long): ThumbSource = when {
    id < 0 -> ThumbSource.ORIGINAL
    readyModified > 0 && readyModified >= fileModified -> ThumbSource.READY
    else -> ThumbSource.ANDROID
}

/** Whether a preview fills a cell without being scaled up, which would look soft. */
fun coversCell(width: Int, height: Int, cellWidth: Int, cellHeight: Int) =
    width >= cellWidth && height >= cellHeight

/** Whether an embedded thumbnail shows the whole picture: some have black bars, or are old. */
fun sameShape(width: Int, height: Int, fullWidth: Int, fullHeight: Int): Boolean {
    if (width <= 0 || height <= 0 || fullWidth <= 0 || fullHeight <= 0) return false
    val ratio = width.toFloat() * fullHeight / (height.toFloat() * fullWidth)
    return ratio > 1 - SHAPE_SLACK && ratio < 1 + SHAPE_SLACK
}

/** A view that draws a picture from [Thumbnails] and holds on to it. */
interface PictureHolder {
    val held: Thumbnails.Thumb?
}

/**
 * Pictures of images and videos, filled and cropped to the size they are drawn at. A ready
 * preview, or a JPEG's embedded thumbnail, is decoded in the quick lane; everything else waits in
 * a slow lane of its own. A picture smaller than its cell is shown first, and the slow lane
 * follows with a sharp one once nothing on screen is blank.
 */
object Thumbnails {
    /** [bitmap] is null if no picture could be made. */
    class Thumb(
        val bitmap: Bitmap?, val modified: Long, val video: Boolean, val source: ThumbSource,
        /** Scaled up from a smaller preview: a sharp one is still to come. */
        val soft: Boolean = false,
        /** Width to height of the whole picture, or 0 if not known. */
        val ratio: Float = 0f,
    ) {
        /** Has been on screen. Main thread. */
        var drawn = false
    }

    class Want(
        key: String, val path: String, val video: Boolean, val width: Int, val height: Int,
        val done: (Thumb) -> Unit,
        /** A PDF, which the path of one in the recycle bin doesn't say. */
        isPdf: Boolean = path.endsWith(".pdf", ignoreCase = true),
    ) : ThumbQueue.Item(key) {
        init {
            pdf = isPdf
        }

        @Volatile
        var signal: CancellationSignal? = null
        /** The soft picture already shown, which the slow lane is to better. */
        @Volatile
        var first: Thumb? = null
    }

    /** Null until MediaStore has been read, which [HomeStore] does. */
    @Volatile
    var ids: MediaIds? = null

    /** Open once the read that [loadIds] started has ended. */
    @Volatile
    private var idsRead: CountDownLatch? = null
    /** Raised by [dropIds], so that a read begun before it is thrown away. */
    @Volatile
    private var idsAge = 0

    /**
     * Has [read] fetch the ids on a thread of its own, unless that is under way. Not left to
     * [HomeStore], whose read is cancelled by opening a folder. Main thread.
     */
    fun loadIds(read: () -> MediaIds?) {
        if (ids != null || idsRead?.count == 1L) return
        val done = CountDownLatch(1)
        idsRead = done
        val age = idsAge
        Thread({
            try {
                val made = read()
                if (age == idsAge && made != null) ids = made
            } catch (e: Exception) {
                // Pictures are then made from the files.
            } finally {
                done.countDown()
            }
        }, "blitz-ids").start()
    }

    /** A path may now be another file's. Main thread. */
    fun dropIds() {
        idsAge++
        idsRead = null
        ids = null
    }

    /** Set before the first picture. */
    lateinit var resolver: ContentResolver
    /** The application's, for first pages of PDFs. Set with [resolver]. */
    lateinit var app: Context

    private val cache = object : LruCache<String, Thumb>(
        minOf(Runtime.getRuntime().maxMemory() / CACHE_SHARE, Int.MAX_VALUE.toLong()).toInt()) {
        override fun sizeOf(key: String, value: Thumb) =
            value.bitmap?.allocationByteCount ?: (key.length * 2 + 64)
    }

    /** Guarded by itself, as is [busy]. */
    private val queue = ThumbQueue<Want>()

    /** Threads at work in the quick lane and the slow one. */
    private val busy = IntArray(3)
    private val threads = intArrayOf(QUICK_THREADS, SLOW_THREADS, PDF_THREADS)

    /** Below listing and search, so that decoding gives way to them. */
    private val lanes = Array(3) { lane ->
        ThreadPoolExecutor(threads[lane], threads[lane], IDLE_SECONDS, TimeUnit.SECONDS,
            LinkedBlockingQueue()) {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + PRIORITY_DROP)
                it.run()
            }, "blitz-thumb")
        }.apply { allowCoreThreadTimeOut(true) }
    }

    /** Null if not known, or if the file has changed since. [modified] is negative if unknown. */
    fun cached(path: String, modified: Long, width: Int, height: Int = width): Thumb? =
        cache.get(key(path, width, height))?.takeIf { modified < 0 || it.modified == modified }

    /** The largest picture of [path] in memory, of whatever size, or null. */
    fun anyPreview(path: String): Thumb? = cache.snapshot().entries
        .filter { it.key.endsWith(path) && it.key.indexOf(':') == it.key.length - path.length - 1 }
        .mapNotNull { entry -> entry.value.takeIf { it.bitmap != null } }
        .maxByOrNull { it.bitmap!!.allocationByteCount }

    /** Rows and home draw different sizes of the same file. */
    private fun key(path: String, width: Int, height: Int) = "$width x $height:$path"

    /** A picture to be made. [done] runs on the main thread, while it is still wanted. */
    fun want(
        path: String, video: Boolean, width: Int, height: Int, done: (Thumb) -> Unit,
        pdf: Boolean = path.endsWith(".pdf", ignoreCase = true),
    ) = Want(key(path, width, height), path, video, width, height, done, pdf)

    /** What a scrolling list wants now, ahead of everything else. See [ThumbQueue.replace]. */
    fun show(owner: Any, wants: List<Want>, scrolling: Boolean) {
        synchronized(queue) {
            queue.idle = !scrolling
            queue.replace(owner, wants, first = true).forEach { it.signal?.cancel() }
            start()
        }
    }

    /** One picture, for what doesn't scroll in a list. */
    fun load(path: String, video: Boolean, width: Int, height: Int, done: (Thumb) -> Unit): Want {
        val want = want(path, video, width, height, done)
        synchronized(queue) {
            queue.replace(want, listOf(want), first = false)
            start()
        }
        return want
    }

    /**
     * The app has left the screen: forgets what was only ahead, and every picture but those
     * [held] by views, which stay in memory whatever is done here.
     */
    fun trim(held: Set<Thumb>) {
        synchronized(queue) { queue.dropHidden().forEach { it.signal?.cancel() } }
        var freed = 0L
        for ((key, thumb) in cache.snapshot()) {
            if (thumb in held) continue
            cache.remove(key)
            freed += thumb.bitmap?.allocationByteCount ?: 0
        }
        Perf.log("thumbTrim held=${held.size} freedKB=${freed / 1024}")
        // A bitmap's memory goes only once it is collected, which an idle app may not do.
        if (freed > 0) Work.home.execute { Runtime.getRuntime().gc() }
    }

    fun cancel(request: Want) {
        synchronized(queue) {
            queue.replace(request, emptyList(), first = false).forEach { it.signal?.cancel() }
        }
    }

    /** Called with [queue] held. */
    private fun start() {
        for (lane in 0..PDF_LANE) {
            while (busy[lane] < threads[lane]) {
                val first = queue.take(lane == 1, lane == PDF_LANE) ?: break
                busy[lane]++
                lanes[lane].execute { drain(lane, first) }
            }
        }
    }

    private fun drain(lane: Int, first: Want) {
        var want: Want? = first
        while (want != null) {
            make(want, slow = lane == 1)
            synchronized(queue) {
                // What went to the slow lane may need it started.
                start()
                want = queue.take(lane == 1, lane == PDF_LANE)
                if (want == null) busy[lane]--
            }
        }
    }

    private fun make(want: Want, slow: Boolean) {
        if (want.first == null) cache.get(want.key)?.let {
            // Another asked for the same, unless the file has changed since.
            if (it.modified == File(want.path).lastModified() / 1000) {
                if (!it.soft) return deliver(want, it)
                showFirst(want, it)
            }
        }
        if (want.pdf) return firstPage(want)
        val first = want.first
        // From the file itself: MediaStore's own would be made from the same embedded thumbnail.
        if (first != null) return if (slow) sharpen(want, first) else later(want)
        if (slow && ids == null) idsRead?.await(IDS_WAIT_MS, TimeUnit.MILLISECONDS)
        val file = File(want.path)
        val modified = file.lastModified()
        val id = ids?.find(want.path) ?: -1
        val ready = if (id < 0) null else File(Environment.getExternalStorageDirectory(),
            "${if (want.video) StorageFolders.MOVIE_PREVIEWS
                else StorageFolders.PICTURE_PREVIEWS}/$id.jpg")
        val source = thumbSource(id, ready?.lastModified() ?: 0, modified)
        // In either lane: the ids may have arrived since the quick one looked.
        var got = if (source == ThumbSource.READY) decodeReady(ready!!, want) else null
        if (got == null) {
            got = if (slow) makeNew(want, file, id, source) ?: return
                else embedded(want) ?: return later(want)
        }
        val thumb = Thumb(got.bitmap, modified / 1000, want.video, got.source,
            got.soft && got.bitmap != null, got.ratio)
        cache.put(want.key, thumb)
        if (!thumb.soft) return deliver(want, thumb)
        showFirst(want, thumb)
        later(want)
    }

    /** To the slow lane, which takes it when its turn comes. */
    private fun later(want: Want) = synchronized(queue) { queue.toSlow(want) }

    /**
     * The thumbnail inside a JPEG: read from the head of the file, far sooner than the picture
     * itself. Null if there is none that will do.
     */
    private fun embedded(want: Want): Got? {
        if (want.video || !(want.path.endsWith(".jpg", true) ||
                want.path.endsWith(".jpeg", true))) return null
        var soft = false
        var ratio = 0f
        val bitmap = try {
            val exif = ExifInterface(want.path)
            val raw = exif.thumbnailBytes ?: return null
            val full = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(want.path, full)
            val small = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
            if (!sameShape(small.width, small.height, full.outWidth, full.outHeight)) return null
            val turn = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
            val way = Orientation(turn, small.width, small.height)
            ratio = Orientation(turn, full.outWidth, full.outHeight)
                .let { it.width.toFloat() / it.height }
            soft = !coversCell(way.width, way.height, want.width, want.height)
            val m = way.matrix()
            val turned = Bitmap.createBitmap(small, 0, 0, small.width, small.height,
                Matrix().apply {
                    setValues(floatArrayOf(m[0], m[1], m[2], m[3], m[4], m[5], 0f, 0f, 1f))
                }, true)
            if (turned !== small) small.recycle()
            fit(turned, want)
        } catch (e: Exception) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        }
        return Got(bitmap, ThumbSource.EMBEDDED, soft, ratio)
    }

    private fun firstPage(want: Want) {
        val modified = File(want.path).lastModified() / 1000
        val signal = CancellationSignal()
        want.signal = signal
        val page = PdfPreviews.make(app, want.path.toByteArray(), want.width,
            want.width * PAGE_TALL, signal)
        if (signal.isCanceled) return
        val bitmap = page?.let { made -> attempt { fit(made, want, app.getColor(R.color.paper_edge)) } }
        val thumb = Thumb(bitmap, modified, false, ThumbSource.ORIGINAL)
        cache.put(want.key, thumb)
        deliver(want, thumb)
    }

    /** A picture, where it came from, and whether it is smaller than its cell. */
    private class Got(
        val bitmap: Bitmap?, val source: ThumbSource, val soft: Boolean, val ratio: Float,
    )

    /** The preview MediaStore keeps ready, or null if it won't decode. */
    private fun decodeReady(ready: File, want: Want): Got? {
        var soft = false
        var ratio = 0f
        val bitmap = attempt {
            decode(ready, want) { wide, high ->
                ratio = wide.toFloat() / high
                soft = !coversCell(wide, high, want.width, want.height)
            }
        }
        return bitmap?.let { Got(it, ThumbSource.READY, soft, ratio) }
    }

    /** Has Android make a preview, or makes one from the file. Null if cancelled. */
    private fun makeNew(want: Want, file: File, id: Long, found: ThumbSource): Got? {
        var source = found
        var bitmap: Bitmap? = null
        var soft = false
        var ratio = 0f
        val sized = { wide: Int, high: Int -> ratio = wide.toFloat() / high }
        val signal = CancellationSignal()
        want.signal = signal
        val size = roomy(want)
        // A ready preview that wouldn't decode leaves only the file.
        if (source == ThumbSource.ANDROID) {
            bitmap = attempt {
                val media = if (want.video) MediaStore.Video.Media.getContentUri(VOLUME)
                    else MediaStore.Images.Media.getContentUri(VOLUME)
                val made = resolver.loadThumbnail(
                    ContentUris.withAppendedId(media, id), size, signal)
                soft = !coversCell(made.width, made.height, want.width, want.height)
                sized(made.width, made.height)
                fit(made, want)
            }
        }
        if (bitmap == null && !signal.isCanceled) {
            source = ThumbSource.ORIGINAL
            soft = false
            // Android's way takes a HEIF's embedded picture, which is far quicker than the
            // whole; too small for a cell this wide. A JPEG's was [embedded]'s to take.
            val heif = (want.path.endsWith(".heic", true) || want.path.endsWith(".heif", true)) &&
                want.width <= Resources.getSystem().displayMetrics.widthPixels / 2
            bitmap = attempt {
                when {
                    want.video -> frame(file, want, signal, sized)
                    heif -> ThumbnailUtils.createImageThumbnail(file, size, signal).let {
                        sized(it.width, it.height)
                        fit(it, want)
                    }
                    else -> decode(file, want, sized)
                }
            }
        }
        if (signal.isCanceled) return null
        return Got(bitmap, source, soft, ratio)
    }

    /** Replaces [first] with a picture from the file itself, or keeps it if there is none. */
    private fun sharpen(want: Want, first: Thumb) {
        val signal = CancellationSignal()
        want.signal = signal
        val file = File(want.path)
        var ratio = first.ratio
        val sized = { wide: Int, high: Int -> ratio = wide.toFloat() / high }
        val bitmap = attempt {
            if (want.video) frame(file, want, signal, sized) else decode(file, want, sized)
        }
        if (signal.isCanceled) return
        val thumb = Thumb(bitmap ?: first.bitmap, first.modified, first.video,
            if (bitmap == null) first.source else ThumbSource.ORIGINAL, ratio = ratio)
        thumb.drawn = first.drawn
        cache.put(want.key, thumb)
        deliver(want, thumb)
    }

    private fun showFirst(want: Want, thumb: Thumb) {
        want.first = thumb
        synchronized(queue) { want.shown = thumb.bitmap != null }
        Work.main.post {
            if (synchronized(queue) { queue.has(want) }) want.done(thumb)
        }
    }

    /** Twice the cell, so that the short side of a wide one still fills it. */
    private fun roomy(want: Want): Size {
        val side = maxOf(want.width, want.height) * 2
        return Size(side, side)
    }

    private inline fun frame(
        file: File, want: Want, signal: CancellationSignal, sized: (Int, Int) -> Unit,
    ): Bitmap {
        val made = ThumbnailUtils.createVideoThumbnail(file, roomy(want), signal)
        sized(made.width, made.height)
        return fit(made, want)
    }

    private const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY

    private fun deliver(want: Want, thumb: Thumb) {
        Work.main.post {
            if (synchronized(queue) { queue.done(want) }) want.done(thumb)
        }
    }

    private inline fun attempt(make: () -> Bitmap): Bitmap? = try {
        make()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** Decoded once, at the size drawn, into graphics memory: drawing it uploads nothing. */
    private inline fun decode(
        file: File, want: Want, crossinline sized: (Int, Int) -> Unit = { _, _ -> },
    ): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            sized(info.size.width, info.size.height)
            val scale = maxOf(want.width.toFloat() / info.size.width,
                want.height.toFloat() / info.size.height)
            val wide = maxOf(want.width, ceil(info.size.width * scale).toInt())
            val high = maxOf(want.height, ceil(info.size.height * scale).toInt())
            decoder.setTargetSize(wide, high)
            val left = (wide - want.width) / 2
            val top = (high - want.height) / 2
            decoder.crop = Rect(left, top, left + want.width, top + want.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
            // Two bytes a pixel where there is nothing to see through.
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
        }

    /** [source], which the system decoded, filled and cropped as [decode] does it. */
    private fun fit(source: Bitmap, want: Want, edge: Int = 0): Bitmap {
        val scale = maxOf(want.width.toFloat() / source.width,
            want.height.toFloat() / source.height)
        val out = Bitmap.createBitmap(want.width, want.height,
            if (source.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565)
        Canvas(out).drawBitmap(source, Matrix().apply {
            setScale(scale, scale)
            postTranslate((want.width - source.width * scale) / 2,
                // A page is known by its head.
                if (edge != 0) 0f else (want.height - source.height * scale) / 2)
        }, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        if (edge != 0) {
            Canvas(out).drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), Paint().apply {
                style = Paint.Style.STROKE
                // Half of it falls outside.
                strokeWidth = Resources.getSystem().displayMetrics.density * 2
                color = edge
            })
        }
        source.recycle()
        return out.copy(Bitmap.Config.HARDWARE, false)?.also { out.recycle() } ?: out
    }
}

/** A dark disc with a white triangle over a video's picture: 9 across a 40 box, and never large. */
object PlayMark {
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    /** For a disc of radius 36. */
    private val triangle = Path().apply {
        moveTo(-12f, -18f)
        lineTo(20f, 0f)
        lineTo(-12f, 18f)
        close()
    }
    private val largest = 16 * Resources.getSystem().displayMetrics.density

    /** The same in both themes. */
    fun colours(@ColorInt discColor: Int, @ColorInt markColor: Int) {
        disc.color = discColor
        mark.color = markColor
    }

    /** Over a picture of [width] by [height] pixels at [left], [top]. */
    fun draw(canvas: Canvas, left: Float, top: Float, width: Int, height: Int) {
        val r = minOf(minOf(width, height) * 9f / 40, largest)
        canvas.save()
        canvas.translate(left + width / 2f, top + height / 2f)
        canvas.drawCircle(0f, 0f, r, disc)
        canvas.scale(r / 36, r / 36)
        canvas.drawPath(triangle, mark)
        canvas.restore()
    }
}
