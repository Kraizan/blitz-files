package app.blitzfiles.view

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.os.Environment
import android.os.Process
import android.util.Size
import app.blitzfiles.NativeCore
import app.blitzfiles.core.Perf
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Work
import app.blitzfiles.core.packList
import app.blitzfiles.preview.Thumbnails
import java.io.File
import java.util.concurrent.Executors

private const val THREADS = 2
/** The most pixels of one decode, where a photo can't be read in tiles. */
private const val MOST_PIXELS = 16_000_000f
/** How far below the default priority decoding runs. */
private const val PRIORITY_DROP = 2

/** One photo or video near the one on show. Read and changed on the main thread. */
class Page(val path: String, val video: Boolean) {
    /** Width to height, or 0 until something has said. */
    var ratio = 0f
    /** The photo's size as seen, pixels, or 0 until its header has been read. */
    var width = 0
    var height = 0
    /** From the list's previews, which own it: cropped to whatever it was made for. */
    var preview: Bitmap? = null
    /** MediaStore's ready preview, whole. */
    var soft: Bitmap? = null
    /** Decoded at the size drawn. */
    var sharp: Bitmap? = null
    var animated: AnimatedImageDrawable? = null
    var failed = false
    /** How its stored pixels are turned, as EXIF says, and whether tiles can be read from it. */
    var turned = 1
    var tiles = false
    /** Bytes and when last changed, seconds; -1 until read. */
    var size = -1L
    var modified = -1L
    var done = false
    var busy = false

    val picture get() = sharp ?: soft ?: preview

    /** What this page holds in memory of its own, bytes. */
    val bytes get() = (soft?.allocationByteCount ?: 0) + (sharp?.allocationByteCount ?: 0) +
        (animated?.let { it.intrinsicWidth * it.intrinsicHeight * 4 } ?: 0)

    fun free() {
        animated?.stop()
        animated = null
        sharp = null
        soft = null
        done = false
    }
}

/**
 * Decodes the photo on show and its neighbours, at the size the view has, on threads of its
 * own. What is no longer near is dropped, and never started if it hadn't been.
 */
class PhotoPages(private val root: ByteArray, private val changed: (Page) -> Unit) {
    private val pool = lazy {
        Executors.newFixedThreadPool(THREADS) {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + PRIORITY_DROP)
                it.run()
            }, "blitz-view")
        }
    }
    /** Most wanted first. */
    private var wanted = listOf<Page>()
    private var viewWidth = 0
    private var viewHeight = 0

    fun page(path: String) = wanted.firstOrNull { it.path == path }

    val bytes get() = wanted.sumOf { it.bytes }

    /** The view has this size: what was decoded for another is decoded again. */
    fun resize(width: Int, height: Int) {
        if (width == viewWidth && height == viewHeight) return
        viewWidth = width
        viewHeight = height
        wanted.forEach { it.done = false }
        pump()
    }

    /** [paths], most wanted first, are all that is kept from now on. */
    fun want(paths: List<String>) {
        val old = wanted.associateBy { it.path }
        wanted = paths.map { path ->
            old[path] ?: Page(path, viewKind(path.substringAfterLast('/')) == ViewKind.VIDEO)
                .also { start ->
                    Thumbnails.anyPreview(path)?.let {
                        start.preview = it.bitmap
                        start.ratio = it.ratio
                    }
                }
        }
        old.values.filter { it !in wanted }.forEach { it.free() }
        pump()
    }

    fun clear() {
        wanted.forEach { it.free() }
        wanted = emptyList()
    }

    /** Memory is short: only the photo on show stays. */
    fun trim() {
        wanted.drop(1).forEach { it.free() }
        wanted = wanted.take(1)
    }

    fun stop() {
        clear()
        if (pool.isInitialized()) pool.value.shutdown()
    }

    private fun pump() {
        if (viewWidth == 0) return
        while (wanted.count { it.busy } < THREADS) {
            val page = nextToLoad(wanted, { it.done }, { it.busy }) ?: return
            page.busy = true
            val width = viewWidth
            val height = viewHeight
            pool.value.execute { load(page, width, height) }
        }
    }

    /** Puts [change] on the main thread, if the page is still wanted. */
    private fun tell(page: Page, change: Page.() -> Unit) = Work.main.post {
        if (page in wanted) {
            page.change()
            changed(page)
        }
    }

    private fun load(page: Page, width: Int, height: Int) {
        try {
            stat(page)
            softPreview(page)
            if (page.video) decodeVideo(page, width, height) else decode(page, width, height)
        } catch (e: Exception) {
            tell(page) { failed = true }
        } catch (e: OutOfMemoryError) {
            tell(page) { failed = true }
        }
        Work.main.post {
            page.busy = false
            // A new size came while it was being decoded.
            page.done = width == viewWidth && height == viewHeight
            pump()
        }
    }

    private fun stat(page: Page) {
        val values = LongArray(2) { -1 }
        NativeCore.statEntries(root, packList(listOf(page.path.toByteArray())), 0, 1, values)
        tell(page) {
            size = values[0]
            modified = values[1]
        }
    }

    private fun softPreview(page: Page) {
        val id = Thumbnails.ids?.find(page.path) ?: return
        if (id < 0) return
        val folder = if (page.video) StorageFolders.MOVIE_PREVIEWS
            else StorageFolders.PICTURE_PREVIEWS
        val ready = File(Environment.getExternalStorageDirectory(), "$folder/$id.jpg")
        if (ready.lastModified() < File(page.path).lastModified() || !ready.exists()) return
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ready)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
            }
        } catch (e: Exception) {
            return
        }
        tell(page) {
            soft = bitmap
            if (ratio == 0f) ratio = bitmap.width.toFloat() / bitmap.height
        }
    }

    private fun decodeVideo(page: Page, width: Int, height: Int) {
        val frame = ThumbnailUtils.createVideoThumbnail(File(page.path), Size(width, height), null)
        tell(page) {
            sharp = frame
            ratio = frame.width.toFloat() / frame.height
        }
    }

    /** At the size the photo has fitted to the view, or its own if that is smaller. */
    private fun decode(page: Page, width: Int, height: Int) {
        val start = Perf.now()
        var mime = ""
        var wide = 0
        var high = 0
        val source = ImageDecoder.createSource(File(page.path))
        val sized = ImageDecoder.OnHeaderDecodedListener { decoder, info, _ ->
            mime = info.mimeType
            wide = info.size.width
            high = info.size.height
            tell(page) { this.width = wide; this.height = high; ratio = wide.toFloat() / high }
            val orientation = exif(page.path)
            val tiles = mime == "image/jpeg" || orientation == 1
            tell(page) { turned = orientation; this.tiles = tiles }
            var scale = minOf(1f, width.toFloat() / wide, height.toFloat() / high)
            // Without tiles there is one decode, so it is as large as is safe.
            if (!tiles) scale = minOf(1f, kotlin.math.sqrt(MOST_PIXELS / (wide.toFloat() * high)))
            decoder.setTargetSize(maxOf(1, (wide * scale).toInt()), maxOf(1, (high * scale).toInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
        }
        val moving = page.path.endsWith(".gif", true) || page.path.endsWith(".webp", true)
        val drawable: Drawable? =
            if (moving) ImageDecoder.decodeDrawable(source, sized) else null
        val bitmap = if (drawable == null) ImageDecoder.decodeBitmap(source, sized)
            else (drawable as? BitmapDrawable)?.bitmap
        val took = Perf.ms(start)
        tell(page) {
            sharp = bitmap
            animated = drawable as? AnimatedImageDrawable
            if (animated != null) tiles = false
            Perf.log("viewerDecode ms=$took px=${wide}x$high")
        }
    }

    private fun exif(path: String): Int = try {
        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1).coerceIn(1, 8)
    } catch (e: Exception) {
        1
    }
}
