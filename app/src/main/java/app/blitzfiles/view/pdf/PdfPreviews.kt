package app.blitzfiles.view.pdf

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.Process
import app.blitzfiles.core.Work
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** How far below the default priority previews run, and with them the service's work for them. */
private const val PRIORITY_DROP = 8
/** For opening the file and drawing its first page, together. */
private const val LIMIT_MS = 4000L
/** How long the process stays after the last preview. */
private const val IDLE_MS = 5000L
private const val MOST_SIDE = 2048

/**
 * The first page of a PDF, fitted inside a box, as a software bitmap shaped like the page. One at
 * a time, in a process apart from any open PDF's, and behind it. A file that fails or takes too
 * long is not tried again while the app lives.
 */
object PdfPreviews {
    class Request internal constructor() {
        @Volatile
        var cancelled = false
            private set

        fun cancel() {
            cancelled = true
        }
    }

    private val thread = ScheduledThreadPoolExecutor(1) {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + PRIORITY_DROP)
            it.run()
        }, "blitz-pdf-preview")
    }.apply { removeOnCancelPolicy = true }

    // All only on [thread].
    private var cache: PreviewCache? = null
    private var session: PdfSession? = null
    private var idle: ScheduledFuture<*>? = null
    private val pixels = PdfPixels()
    private val bad = HashSet<String>()

    /** [done] runs on the main thread, with null if there is no picture, unless cancelled. */
    fun load(
        context: Context, path: ByteArray, width: Int, height: Int, done: (Bitmap?) -> Unit,
    ): Request {
        val request = Request()
        val app = context.applicationContext
        thread.execute {
            if (request.cancelled) return@execute
            val bitmap = guarded(app, path, width, height)
            Work.main.post { if (!request.cancelled) done(bitmap) }
        }
        return request
    }

    /**
     * The picture already on disk, of whatever size, or null. Starts no process and waits for no
     * other preview. Blocking.
     */
    fun stored(context: Context, path: ByteArray): Bitmap? {
        val stat = PdfFiles.stat(path) ?: return null
        val store = PreviewCache(File(context.cacheDir, "pdf-previews"))
        return store.read(store.key(path, stat.st_size, stat.st_mtime), MOST_SIDE, MOST_SIDE, true)
    }

    /** The same, for a thread that may wait. Null also if [signal] cancels it. */
    fun make(
        context: Context, path: ByteArray, width: Int, height: Int, signal: CancellationSignal,
    ): Bitmap? {
        val app = context.applicationContext
        val finished = CountDownLatch(1)
        var result: Bitmap? = null
        val task = thread.submit {
            try {
                if (!signal.isCanceled) result = guarded(app, path, width, height)
            } finally {
                finished.countDown()
            }
        }
        signal.setOnCancelListener {
            task.cancel(false)
            finished.countDown()
        }
        finished.await()
        signal.setOnCancelListener(null)
        return result.takeUnless { signal.isCanceled }
    }

    private fun guarded(
        context: Context, path: ByteArray, width: Int, height: Int,
    ): Bitmap? {
        idle?.cancel(false)
        return try {
            preview(context, path, width.coerceIn(1, MOST_SIDE), height.coerceIn(1, MOST_SIDE))
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            idle = thread.schedule(::rest, IDLE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun preview(context: Context, path: ByteArray, width: Int, height: Int): Bitmap? {
        val stat = PdfFiles.stat(path) ?: return null
        val store = cache ?: PreviewCache(File(context.cacheDir, "pdf-previews"))
            .also { cache = it }
        val key = store.key(path, stat.st_size, stat.st_mtime)
        store.read(key, width, height)?.let { return it }
        if (key in bad) return null
        PdfGate.awaitIdle()
        val file = PdfFiles.open(path) ?: return null
        val made = file.use {
            val current = session?.takeUnless { old -> old.lost }
                ?: PdfSession(context, "preview").also { next -> session = next }
            // Not being able to start the process says nothing about the file.
            if (!current.connect()) {
                rest()
                return null
            }
            try {
                draw(current, it, width, height)
            } catch (e: PdfDied) {
                null
            }
        }
        if (made == null) bad.add(key) else store.write(key, made)
        return made
    }

    private fun draw(
        current: PdfSession, file: android.os.ParcelFileDescriptor, width: Int, height: Int,
    ): Bitmap? {
        val started = System.nanoTime()
        fun left() = maxOf(1L, LIMIT_MS - (System.nanoTime() - started) / 1_000_000)
        val (status, count) = current.open(file, null, left())
        if (status != PdfProtocol.OK || count == 0) return null
        val size = current.sizes(0, 1, left()) ?: return null
        if (size.size < 2 || size[0] <= 0 || size[1] <= 0) return null
        val scale = minOf(width.toFloat() / size[0], height.toFloat() / size[1])
        val wide = (size[0] * scale).toInt().coerceIn(1, width)
        val high = (size[1] * scale).toInt().coerceIn(1, height)
        val memory = pixels.memory(wide, high)
        if (!current.render(PdfSpec(0, wide, high, scale, 0f, 0f), memory, left())) return null
        return pixels.bitmap(wide, high, hardware = false)
    }

    /** Ends the process and frees the memory until the next preview. */
    private fun rest() {
        session?.close()
        session = null
        pixels.close()
    }
}
